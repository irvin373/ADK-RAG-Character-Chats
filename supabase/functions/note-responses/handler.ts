// Pure / dependency-injected core handler for note-responses (V8, V9, AC5, C13, R17).

import {
  buildSystemPrompt,
  type Evidence,
  extractMood,
  type Memory,
  type Mood,
  parseSegments,
  type Persona,
  type Segment,
  type SocialContext,
} from '../_shared/chat-prompt.ts';
import { CHAT_MODEL } from '../_shared/gemini.ts';
import { selectNoteResponders, type TriageCandidate, type TriageOptions } from './triage.ts';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const EVIDENCE_LIMIT = 6;
const VOICE_LIMIT = 4;
const MEMORY_LIMIT = 5;

export interface UserNoteRow {
  id: string;
  user_id: string;
  body: string;
  expires_at: string;
  responses_at: string | null;
}

export interface EligibleCharacter extends TriageCandidate {
  version_id: string;
  persona: Persona;
}

export interface SocialContextRow {
  note_body: string | null;
  note_kind: string | null;
  event_summary: string | null;
  what_i_know: string | null;
  what_i_am_hiding: string | null;
  my_stance: string | null;
}

export interface SearchCanonArgs {
  p_query: string;
  p_version_id: string;
  p_character_id: string;
  p_story_time: null;
  p_embedding: string | null;
  p_limit: number;
  p_record_types: string[];
}

export interface SearchUserMemoriesArgs {
  p_user_id: string;
  p_character_id: string;
  p_embedding: string | null;
  p_limit: number;
}

export interface LogGenerationArgs {
  p_kind: 'note_reply';
  p_character_id: string;
  p_session_id: string | null;
  p_turn_id: null;
  p_system_prompt: string;
  p_input: string;
  p_output: string;
  p_model: string;
  p_finish_reason: string | null;
  p_latency_ms: number;
  p_rejected_reason: string | null;
  p_user_id: string;
}

export interface NoteResponsesDeps {
  getUser(): Promise<{ userId: string | null; authUnavailable?: boolean }>;
  userExists(userId: string): Promise<boolean>;
  getNoteById(noteId: string): Promise<UserNoteRow | null>;
  getNewestLiveNote(userId: string, nowIso: string): Promise<UserNoteRow | null>;
  markNoteAnswered(noteId: string): Promise<boolean>;
  loadEligibleCharacters(userId: string): Promise<EligibleCharacter[]>;
  embedQuery(text: string): Promise<number[] | null>;
  searchCanon(args: SearchCanonArgs): Promise<Evidence[]>;
  searchUserMemories(args: SearchUserMemoriesArgs): Promise<Memory[]>;
  getSocialContext(characterId: string): Promise<SocialContextRow | null>;
  generateReply(opts: {
    system: string;
    message: string;
  }): Promise<{ text: string; finishReason: string | null; latencyMs: number }>;
  ensureChatSession(userId: string, characterId: string): Promise<string>;
  insertAssistantMessage(row: {
    session_id: string;
    turn_id: null;
    user_id: string;
    role: 'assistant';
    note_quote: string;
    raw_text: string;
    segments_json: Segment[];
  }): Promise<void>;
  updateSessionAfterReply(args: {
    session_id: string;
    updated_at: string;
    mood: Mood | null;
  }): Promise<void>;
  logGeneration(args: LogGenerationArgs): Promise<void>;
  log(message: string): void;
  now?: () => Date;
  triageOptions?: TriageOptions;
}

export interface HandlerResult {
  status: number;
  body: Record<string, unknown>;
}

export function isMissingUserError(err: unknown): boolean {
  if (!err || typeof err !== 'object') return false;
  const record = err as { code?: unknown; status?: unknown; message?: unknown };
  if (record.code === '23503' || record.code === 'user_not_found' || record.status === 404) {
    return true;
  }
  if (typeof record.message === 'string') {
    const lower = record.message.toLowerCase();
    return lower.includes('user not found') || lower.includes('foreign key');
  }
  return false;
}

function buildUserNoteReplyPrompt(noteBody: string): string {
  return [
    `The player just posted a public note on their status:\n"${noteBody}"`,
    '',
    'Send them a direct message reacting to their note as yourself, in your texting voice.',
    'Keep it natural and concise (1-2 short spoken lines, optional brief *action* line).',
    'React directly to what they posted without repeating it verbatim as a prompt.',
    'End with [mood:x] on its own final line.',
  ].join('\n');
}

function toSocialContext(row: SocialContextRow | null): SocialContext | null {
  if (!row || !row.note_body) return null;
  return {
    note: row.note_body,
    eventSummary: row.what_i_know ?? row.event_summary ?? null,
    hiding: row.what_i_am_hiding ?? null,
    stance: row.my_stance ?? null,
  };
}

/** Handles one note-responses invocation with injected dependencies. */
export async function handleNoteResponses(
  deps: NoteResponsesDeps,
  rawBody: unknown,
): Promise<HandlerResult> {
  const { userId, authUnavailable } = await deps.getUser();
  if (authUnavailable) {
    return { status: 500, body: { error: 'auth_unavailable' } };
  }
  if (!userId) {
    return { status: 401, body: { error: 'not_authenticated' } };
  }

  let requestedNoteId: string | null = null;
  if (rawBody !== undefined) {
    if (typeof rawBody !== 'object' || rawBody === null || Array.isArray(rawBody)) {
      return { status: 400, body: { error: 'bad_request' } };
    }
    const candidateId = (rawBody as Record<string, unknown>).note_id;
    if (candidateId !== undefined && candidateId !== null) {
      if (typeof candidateId !== 'string' || !UUID_RE.test(candidateId)) {
        return { status: 400, body: { error: 'invalid_note_id' } };
      }
      requestedNoteId = candidateId;
    }
  }

  const now = (deps.now ?? (() => new Date()))();
  const nowIso = now.toISOString();

  // C13: treat a missing/deleted user as a clean no-op without throwing.
  if (!(await deps.userExists(userId))) {
    deps.log(`note-responses: user ${userId} missing; skipping`);
    return { status: 200, body: { ok: true, skipped: 'user_missing', replies: 0 } };
  }

  let note: UserNoteRow | null;
  if (requestedNoteId) {
    note = await deps.getNoteById(requestedNoteId);
    if (!note || note.user_id !== userId) {
      if (!(await deps.userExists(userId))) {
        deps.log(`note-responses: user ${userId} deleted while loading note; skipping`);
        return { status: 200, body: { ok: true, skipped: 'user_missing', replies: 0 } };
      }
      return { status: 404, body: { error: 'note_not_found' } };
    }
    const expiresMs = Date.parse(note.expires_at);
    if (!Number.isFinite(expiresMs) || expiresMs <= now.getTime()) {
      return { status: 400, body: { error: 'note_expired' } };
    }
  } else {
    note = await deps.getNewestLiveNote(userId, nowIso);
    if (!note) {
      return { status: 200, body: { ok: true, replies: 0, skipped: 'no_live_note' } };
    }
  }

  // V9 / AC5: claim the note atomically BEFORE any Gemini or retrieval call.
  const claimed = await deps.markNoteAnswered(note.id);
  if (!claimed) {
    return { status: 200, body: { ok: true, replies: 0, already_answered: true } };
  }

  const eligible = await deps.loadEligibleCharacters(userId);
  const chosen = selectNoteResponders(note.body, eligible, deps.triageOptions);
  if (chosen.length === 0) {
    return { status: 200, body: { ok: true, note_id: note.id, replies: 0 } };
  }

  let embeddingLiteral: string | null = null;
  try {
    const vec = await deps.embedQuery(note.body);
    embeddingLiteral = vec ? JSON.stringify(vec) : null;
  } catch (e) {
    deps.log(
      `note-responses: query embedding failed, falling back to keyword search: ${
        e instanceof Error ? e.message : String(e)
      }`,
    );
  }

  const userPrompt = buildUserNoteReplyPrompt(note.body);
  const repliedCharacterIds: string[] = [];

  for (const character of chosen) {
    const [evidence, voice, memories, socialRow] = await Promise.all([
      deps.searchCanon({
        p_query: note.body,
        p_version_id: character.version_id,
        p_character_id: character.character_id,
        p_story_time: null,
        p_embedding: embeddingLiteral,
        p_limit: EVIDENCE_LIMIT,
        p_record_types: ['event_summary', 'fact', 'lore', 'perspective'],
      }),
      deps.searchCanon({
        p_query: note.body,
        p_version_id: character.version_id,
        p_character_id: character.character_id,
        p_story_time: null,
        p_embedding: embeddingLiteral,
        p_limit: VOICE_LIMIT,
        p_record_types: ['dialogue'],
      }),
      deps.searchUserMemories({
        p_user_id: userId,
        p_character_id: character.character_id,
        p_embedding: embeddingLiteral,
        p_limit: MEMORY_LIMIT,
      }),
      deps.getSocialContext(character.character_id),
    ]);

    const systemPrompt = buildSystemPrompt({
      persona: character.persona,
      social: toSocialContext(socialRow),
      evidence,
      voice,
      memories,
      scenario: null,
    });

    let rawOutput = '';
    let finishReason: string | null = null;
    let latencyMs = 0;

    try {
      const gen = await deps.generateReply({ system: systemPrompt, message: userPrompt });
      rawOutput = gen.text;
      finishReason = gen.finishReason;
      latencyMs = gen.latencyMs;
    } catch (e) {
      const why = e instanceof Error ? e.message : String(e);
      deps.log(`note-responses: generation failed for ${character.character_id}: ${why}`);
      await deps.logGeneration({
        p_kind: 'note_reply',
        p_character_id: character.character_id,
        p_session_id: null,
        p_turn_id: null,
        p_system_prompt: systemPrompt,
        p_input: userPrompt,
        p_output: '',
        p_model: CHAT_MODEL,
        p_finish_reason: null,
        p_latency_ms: 0,
        p_rejected_reason: `generation_error:${why.slice(0, 120)}`,
        p_user_id: userId,
      });
      continue;
    }

    const { text: cleaned, mood } = extractMood(rawOutput);
    const segments = parseSegments(cleaned);

    if (!cleaned.trim() || segments.length === 0) {
      await deps.logGeneration({
        p_kind: 'note_reply',
        p_character_id: character.character_id,
        p_session_id: null,
        p_turn_id: null,
        p_system_prompt: systemPrompt,
        p_input: userPrompt,
        p_output: rawOutput,
        p_model: CHAT_MODEL,
        p_finish_reason: finishReason,
        p_latency_ms: latencyMs,
        p_rejected_reason: 'empty_completion',
        p_user_id: userId,
      });
      continue;
    }

    try {
      const sessionId = await deps.ensureChatSession(userId, character.character_id);
      await deps.insertAssistantMessage({
        session_id: sessionId,
        turn_id: null,
        user_id: userId,
        role: 'assistant',
        note_quote: note.body,
        raw_text: cleaned,
        segments_json: segments,
      });
      await deps.updateSessionAfterReply({
        session_id: sessionId,
        updated_at: (deps.now ?? (() => new Date()))().toISOString(),
        mood,
      });
      await deps.logGeneration({
        p_kind: 'note_reply',
        p_character_id: character.character_id,
        p_session_id: sessionId,
        p_turn_id: null,
        p_system_prompt: systemPrompt,
        p_input: userPrompt,
        p_output: rawOutput,
        p_model: CHAT_MODEL,
        p_finish_reason: finishReason,
        p_latency_ms: latencyMs,
        p_rejected_reason: null,
        p_user_id: userId,
      });
      repliedCharacterIds.push(character.character_id);
    } catch (e) {
      if (isMissingUserError(e) || !(await deps.userExists(userId))) {
        deps.log(`note-responses: user ${userId} deleted mid-processing; stopping gracefully`);
        return { status: 200, body: { ok: true, skipped: 'user_missing', replies: 0 } };
      }
      const why = e instanceof Error ? e.message : String(e);
      deps.log(`note-responses: persist failed for ${character.character_id}: ${why}`);
      await deps.logGeneration({
        p_kind: 'note_reply',
        p_character_id: character.character_id,
        p_session_id: null,
        p_turn_id: null,
        p_system_prompt: systemPrompt,
        p_input: userPrompt,
        p_output: rawOutput,
        p_model: CHAT_MODEL,
        p_finish_reason: finishReason,
        p_latency_ms: latencyMs,
        p_rejected_reason: `persist_error:${why.slice(0, 120)}`,
        p_user_id: userId,
      });
    }
  }

  return {
    status: 200,
    body: {
      ok: true,
      note_id: note.id,
      replies: repliedCharacterIds.length,
      character_ids: repliedCharacterIds,
    },
  };
}
