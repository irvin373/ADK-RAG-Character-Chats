// Shared by the terminal chat (main.ts) and the web chat (web.ts).
import {
  createDb,
  createEmbed,
  createRagCallback,
  createSearchCanonTool,
  loadScope,
} from './rag.ts';

function env(name: string): string {
  const value = process.env[name];
  if (!value) throw new Error(`${name} is not set in .env`);
  return value;
}

// mode: callback (step 2), tool (step 3) or off (step 1).
export async function buildRag(mode: string, log: (line: string) => void = console.log) {
  if (mode === 'off') return {};
  if (mode !== 'callback' && mode !== 'tool') throw new Error(`unknown RAG mode: ${mode}`);
  const db = createDb(
    // Port from [api] in supabase/config.toml.
    process.env.SUPABASE_URL ?? 'http://127.0.0.1:55321',
    env('SUPABASE_SERVICE_ROLE_KEY'),
  );
  const scope = await loadScope(db, 'edward', process.env.SCENARIO_SLUG, process.env.STORY_TIME);
  const options = { scope, db, embed: createEmbed(env('GEMINI_API_KEY')), log };
  return mode === 'tool'
    ? { tools: [createSearchCanonTool(options)] }
    : { beforeModelCallback: createRagCallback(options) };
}
