// Step 2: retrieval runs before every model call. The code decides, not the model.
import { appendInstructions, FunctionTool } from '@google/adk';
import type { Context, LlmRequest } from '@google/adk';

// Same values as supabase/functions/_shared/gemini.ts and chat/index.ts.
const EMBEDDING_MODEL = 'gemini-embedding-001';
const EMBEDDING_DIMENSION = 768;
const EVIDENCE_LIMIT = 8;
const VOICE_LIMIT = 5;

export interface Scope {
  versionId: string;
  characterId: string;
  storyTime: number;
}

export interface Db {
  rpc(name: string, body: Record<string, unknown>): Promise<any[]>;
  select(table: string, query: Record<string, string>): Promise<any[]>;
}

type Embed = (text: string) => Promise<number[]>;

/** The service role key bypasses row security, so the lab only talks to a local stack. */
export function requireLocalUrl(url: string): string {
  if (!['127.0.0.1', 'localhost', '[::1]'].includes(new URL(url).hostname)) {
    throw new Error('SUPABASE_URL must be a local Supabase instance');
  }
  return url;
}

export function createDb(url: string, serviceRoleKey: string): Db {
  const base = `${requireLocalUrl(url)}/rest/v1`;
  const headers = {
    apikey: serviceRoleKey,
    Authorization: `Bearer ${serviceRoleKey}`,
    'Content-Type': 'application/json',
  };
  async function request(path: string, init: RequestInit = {}) {
    const res = await fetch(`${base}/${path}`, { ...init, headers });
    if (!res.ok) throw new Error(`supabase ${res.status}: ${(await res.text()).slice(0, 300)}`);
    return res.json();
  }
  return {
    rpc: (name, body) => request(`rpc/${name}`, { method: 'POST', body: JSON.stringify(body) }),
    select: (table, query) => request(`${table}?${new URLSearchParams(query)}`),
  };
}

export function createEmbed(apiKey: string): Embed {
  return async (text) => {
    const res = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/${EMBEDDING_MODEL}:embedContent`,
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'x-goog-api-key': apiKey },
        body: JSON.stringify({
          model: `models/${EMBEDDING_MODEL}`,
          content: { parts: [{ text }] },
          outputDimensionality: EMBEDDING_DIMENSION,
          taskType: 'RETRIEVAL_QUERY',
        }),
      },
    );
    if (!res.ok) throw new Error(`embed failed ${res.status}: ${(await res.text()).slice(0, 300)}`);
    const values: number[] = (await res.json())?.embedding?.values ?? [];
    if (values.length !== EMBEDDING_DIMENSION) {
      throw new Error(`expected ${EMBEDDING_DIMENSION} dims, got ${values.length}`);
    }
    // Truncated embeddings are not unit length, and cosine search assumes they are.
    const norm = Math.hypot(...values) || 1;
    return values.map((x) => x / norm);
  };
}

/** Version, character and story time come from the database, never from the chat. */
export async function loadScope(
  db: Db,
  slug: string,
  scenarioSlug?: string,
  storyTimeOverride?: string,
): Promise<Scope> {
  const [character] = await db.select('characters', { slug: `eq.${slug}`, select: 'id,story_id' });
  if (!character) throw new Error(`character not found: ${slug}`);

  const [version] = await db.select('story_versions', {
    story_id: `eq.${character.story_id}`,
    status: 'eq.approved',
    order: 'published_at.desc',
    limit: '1',
    select: 'id',
  });
  if (!version) throw new Error('no approved story version; publish the canon first');

  // Lab-only: set by whoever starts the process, still never by the chat.
  if (storyTimeOverride) {
    const storyTime = Number(storyTimeOverride);
    if (!Number.isInteger(storyTime)) throw new Error('STORY_TIME must be an integer');
    return { versionId: version.id, characterId: character.id, storyTime };
  }

  const [scenario] = await db.select('chat_scenarios', {
    version_id: `eq.${version.id}`,
    character_id: `eq.${character.id}`,
    active: 'is.true',
    ...(scenarioSlug ? { slug: `eq.${scenarioSlug}` } : {}),
    order: 'story_time_order.asc.nullslast',
    limit: '1',
    select: 'slug,story_time_order',
  });
  if (!scenario) throw new Error('no active scenario for this character; set STORY_TIME');
  // A null story time would turn the spoiler filter off inside search_canon.
  if (typeof scenario.story_time_order !== 'number') {
    throw new Error(`scenario ${scenario.slug} has no story_time_order`);
  }
  return { versionId: version.id, characterId: character.id, storyTime: scenario.story_time_order };
}

interface RagOptions {
  scope: Scope;
  db: Db;
  embed: Embed;
  log?: (line: string) => void;
}

/** The search itself, shared by step 2 (callback) and step 3 (tool). */
function createRetriever({ scope, db, embed }: RagOptions) {
  return async (query: string) => {
    const embedding = JSON.stringify(await embed(query));
    const search = (limit: number, types: string[]) =>
      db.rpc('search_canon', {
        p_query: query,
        p_version_id: scope.versionId,
        p_character_id: scope.characterId,
        p_story_time: scope.storyTime,
        p_embedding: embedding,
        p_limit: limit,
        p_record_types: types,
      });
    const [evidence, voice] = await Promise.all([
      search(EVIDENCE_LIMIT, ['event_summary', 'fact', 'lore', 'perspective']),
      search(VOICE_LIMIT, ['dialogue']),
    ]);
    return { evidence, voice };
  };
}

export function createRagCallback(options: RagOptions) {
  const { log = console.log } = options;
  const retrieve = createRetriever(options);

  return async ({ context, request }: { context: Context; request: LlmRequest }) => {
    const query = context.userContent?.parts?.map((p) => p.text ?? '').join(' ').trim();
    if (!query) return undefined;

    const { evidence, voice } = await retrieve(query);
    const rows = [...evidence, ...voice];
    log(`[rag] ${rows.length} chunks: ${rows.map((r) => r.record_id).join(', ')}`);

    const list = (items: any[]) => items.map((r) => `- ${r.content}`).join('\n') || '- (none)';
    appendInstructions(request, [
      `Canon you may rely on:\n${list(evidence)}\n\nHow you have spoken before:\n${list(voice)}`,
    ]);
    return undefined; // undefined lets the model call proceed
  };
}

// Step 3: the same search as a tool. Now the model decides if and what to search.
export function createSearchCanonTool(options: RagOptions) {
  const { log = console.log } = options;
  const retrieve = createRetriever(options);

  return new FunctionTool({
    name: 'search_canon',
    description:
      'Search what you remember of the story. Use it before stating anything about past ' +
      'events, other characters, or things you have said.',
    // Only the query is exposed. Scope stays in the closure, out of the model's reach.
    parameters: {
      type: 'OBJECT' as any,
      properties: {
        query: { type: 'STRING' as any, description: 'What to look for, in English.' },
      },
      required: ['query'],
    },
    execute: async (input: unknown) => {
      const query = String((input as { query?: unknown }).query ?? '').trim();
      if (!query) return { evidence: [], voice: [] };

      const { evidence, voice } = await retrieve(query);
      const rows = [...evidence, ...voice];
      log(`[tool] search_canon("${query}") -> ${rows.length} chunks: ${rows.map((r) => r.record_id).join(', ')}`);
      return { evidence: evidence.map((r) => r.content), voice: voice.map((r) => r.content) };
    },
  });
}
