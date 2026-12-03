import { assertEquals, assertMatch } from 'jsr:@std/assert@1';
import {
  COMMON_EMOJI,
  type Mood,
  TWEET_REGISTER,
  TYPED_NOT_SPOKEN,
} from '../_shared/chat-prompt.ts';
import {
  type EligibleCharacter,
  handleNoteResponses,
  type LogGenerationArgs,
  type NoteResponsesDeps,
  type SearchCanonArgs,
  type UserNoteRow,
} from './handler.ts';

const USER_ID = '11111111-1111-1111-1111-111111111111';
const OTHER_USER_ID = '22222222-2222-2222-2222-222222222222';
const NOTE_ID = '33333333-3333-3333-3333-333333333333';
const CHAR_ID = '44444444-4444-4444-4444-444444444444';
const VERSION_ID = '55555555-5555-5555-5555-555555555555';
const SESSION_ID = '66666666-6666-6666-6666-666666666666';

const NOW = new Date('2026-12-03T16:00:00.000Z');

const sampleNote: UserNoteRow = {
  id: NOTE_ID,
  user_id: USER_ID,
  body: 'cant believe tonight happened',
  expires_at: '2026-12-04T16:00:00.000Z',
  responses_at: null,
};

const sampleChar: EligibleCharacter = {
  character_id: CHAR_ID,
  slug: 'vikar',
  display_name: 'Vikar Montebello',
  version_id: VERSION_ID,
  persona: {
    display_name: 'Vikar Montebello',
    identity: { role: 'Advisor son' },
    persona: { core: 'Composed', posting_style: { register: 'short' } },
    speech_style: { register: 'Formal' },
    motivations: { primary: 'Duty' },
    boundaries: {},
  },
};

function makeFakeDeps(over: Partial<NoteResponsesDeps> = {}) {
  const calls = {
    markClaimed: [] as string[],
    embedCalls: 0,
    geminiCalls: [] as { system: string; message: string }[],
    searchCanonCalls: [] as SearchCanonArgs[],
    logGenCalls: [] as LogGenerationArgs[],
    insertedMessages: [] as Record<string, unknown>[],
    sessionUpdates: [] as { session_id: string; updated_at: string; mood: Mood | null }[],
    logs: [] as string[],
  };

  const deps: NoteResponsesDeps = {
    getUser: () => Promise.resolve({ userId: USER_ID }),
    userExists: () => Promise.resolve(true),
    getNoteById: () => Promise.resolve(sampleNote),
    getNewestLiveNote: () => Promise.resolve(sampleNote),
    markNoteAnswered: (id) => {
      calls.markClaimed.push(id);
      return Promise.resolve(true);
    },
    loadEligibleCharacters: () => Promise.resolve([sampleChar]),
    embedQuery: () => {
      calls.embedCalls++;
      return Promise.resolve(new Array(768).fill(0.01));
    },
    searchCanon: (args) => {
      calls.searchCanonCalls.push(args);
      return Promise.resolve([{ record_id: 'E01', record_type: 'fact', content: 'canon fact' }]);
    },
    searchUserMemories: () => Promise.resolve([{ content: 'likes tea', memory_kind: 'fact' }]),
    getSocialContext: () =>
      Promise.resolve({
        note_body: 'not him again',
        note_kind: 'text',
        event_summary: 'corridor run-in',
        what_i_know: 'saw him',
        what_i_am_hiding: 'kept the note',
        my_stance: 'guarded',
      }),
    generateReply: (opts) => {
      calls.geminiCalls.push(opts);
      return Promise.resolve({
        text: '*He glances up.* wait what happened tonight\n[mood:warm]',
        finishReason: 'STOP',
        latencyMs: 42,
      });
    },
    ensureChatSession: () => Promise.resolve(SESSION_ID),
    insertAssistantMessage: (row) => {
      calls.insertedMessages.push(row);
      return Promise.resolve();
    },
    updateSessionAfterReply: (args) => {
      calls.sessionUpdates.push(args);
      return Promise.resolve();
    },
    logGeneration: (args) => {
      calls.logGenCalls.push(args);
      return Promise.resolve();
    },
    log: (m) => {
      calls.logs.push(m);
    },
    now: () => NOW,
    triageOptions: { rng: () => 0.4 },
    ...over,
  };

  return { deps, calls };
}

Deno.test('returns 401 when unauthenticated and 400 on invalid note_id UUID', async () => {
  const unauth = makeFakeDeps({ getUser: () => Promise.resolve({ userId: null }) });
  const r1 = await handleNoteResponses(unauth.deps, {});
  assertEquals(r1.status, 401);
  assertEquals(unauth.calls.geminiCalls.length, 0);

  const badUuid = makeFakeDeps();
  const r2 = await handleNoteResponses(badUuid.deps, { note_id: 'not-a-uuid' });
  assertEquals(r2.status, 400);
  assertEquals(badUuid.calls.geminiCalls.length, 0);
});

Deno.test('(a) mark_note_answered false triggers ZERO Gemini calls', async () => {
  const { deps, calls } = makeFakeDeps({
    markNoteAnswered: (id) => {
      calls.markClaimed.push(id);
      return Promise.resolve(false);
    },
  });

  const res = await handleNoteResponses(deps, { note_id: NOTE_ID });
  assertEquals(res.status, 200);
  assertEquals(res.body, { ok: true, replies: 0, already_answered: true });
  assertEquals(calls.markClaimed, [NOTE_ID]);
  assertEquals(calls.embedCalls, 0);
  assertEquals(calls.geminiCalls.length, 0);
  assertEquals(calls.searchCanonCalls.length, 0);
});

Deno.test('(b) missing user returns no-op without throwing (upfront and mid-processing)', async () => {
  const upfront = makeFakeDeps({ userExists: () => Promise.resolve(false) });
  const r1 = await handleNoteResponses(upfront.deps, { note_id: NOTE_ID });
  assertEquals(r1.status, 200);
  assertEquals(r1.body, { ok: true, skipped: 'user_missing', replies: 0 });
  assertEquals(upfront.calls.geminiCalls.length, 0);
  assertEquals(upfront.calls.logs.length, 1);

  const midFlight = makeFakeDeps({
    ensureChatSession: () => Promise.reject({ code: '23503', message: 'violates foreign key user_id' }),
  });
  const r2 = await handleNoteResponses(midFlight.deps, { note_id: NOTE_ID });
  assertEquals(r2.status, 200);
  assertEquals(r2.body, { ok: true, skipped: 'user_missing', replies: 0 });
  assertEquals(midFlight.calls.logs.length, 1);
});

Deno.test('(c) & (d) full flow: search_canon gets p_story_time: null (no episode param) and log_generation gets p_user_id', async () => {
  const { deps, calls } = makeFakeDeps();

  // Also verify omitting note_id fetches newest live note.
  const res = await handleNoteResponses(deps, {});
  assertEquals(res.status, 200);
  assertEquals(res.body.ok, true);
  assertEquals(res.body.replies, 1);

  // (d) search_canon receives p_story_time: null and NO episode parameter
  assertEquals(calls.searchCanonCalls.length >= 1, true);
  for (const sc of calls.searchCanonCalls) {
    assertEquals(sc.p_story_time, null);
    const keys = Object.keys(sc as unknown as Record<string, unknown>);
    assertEquals(keys.some((k) => k.toLowerCase().includes('episode')), false);
  }

  // Prompt reuses _shared/chat-prompt.ts voice constants and user's note body
  assertEquals(calls.geminiCalls.length, 1);
  assertEquals(calls.geminiCalls[0].system.includes(TWEET_REGISTER), true);
  assertEquals(calls.geminiCalls[0].system.includes(TYPED_NOT_SPOKEN), true);
  assertEquals(calls.geminiCalls[0].system.includes(COMMON_EMOJI), true);
  assertMatch(calls.geminiCalls[0].message, /cant believe tonight happened/);

  // Assistant message inserted with turn_id: null, note_quote, parsed segments
  assertEquals(calls.insertedMessages.length, 1);
  assertEquals(calls.insertedMessages[0].turn_id, null);
  assertEquals(calls.insertedMessages[0].role, 'assistant');
  assertEquals(calls.insertedMessages[0].note_quote, sampleNote.body);
  assertEquals(calls.insertedMessages[0].raw_text, '*He glances up.* wait what happened tonight');
  assertEquals(calls.insertedMessages[0].segments_json, [
    { type: 'narration', text: 'He glances up.' },
    { type: 'dialogue', text: 'wait what happened tonight' },
  ]);

  // Session updated with allowlisted mood
  assertEquals(calls.sessionUpdates.length, 1);
  assertEquals(calls.sessionUpdates[0].mood, 'warm');

  // (c) log_generation gets p_kind: 'note_reply' and p_user_id
  assertEquals(calls.logGenCalls.length, 1);
  assertEquals(calls.logGenCalls[0].p_kind, 'note_reply');
  assertEquals(calls.logGenCalls[0].p_user_id, USER_ID);
  assertEquals(calls.logGenCalls[0].p_session_id, SESSION_ID);
});

Deno.test('rejects foreign or expired notes before claiming or calling Gemini', async () => {
  const foreign = makeFakeDeps({
    getNoteById: () => Promise.resolve({ ...sampleNote, user_id: OTHER_USER_ID }),
  });
  const r1 = await handleNoteResponses(foreign.deps, { note_id: NOTE_ID });
  assertEquals(r1.status, 404);
  assertEquals(foreign.calls.markClaimed.length, 0);
  assertEquals(foreign.calls.geminiCalls.length, 0);

  const expired = makeFakeDeps({
    getNoteById: () =>
      Promise.resolve({ ...sampleNote, expires_at: '2026-12-03T15:00:00.000Z' }),
  });
  const r2 = await handleNoteResponses(expired.deps, { note_id: NOTE_ID });
  assertEquals(r2.status, 400);
  assertEquals(expired.calls.markClaimed.length, 0);
  assertEquals(expired.calls.geminiCalls.length, 0);
});

Deno.test('non-allowlisted mood from extractMood yields null and does not overwrite session mood', async () => {
  const { deps, calls } = makeFakeDeps({
    generateReply: (opts) => {
      calls.geminiCalls.push(opts);
      return Promise.resolve({
        text: 'wait fr?\n[mood:ecstatic]',
        finishReason: 'STOP',
        latencyMs: 10,
      });
    },
  });

  const res = await handleNoteResponses(deps, { note_id: NOTE_ID });
  assertEquals(res.status, 200);
  assertEquals(calls.sessionUpdates[0].mood, null);
  assertEquals(calls.insertedMessages[0].raw_text, 'wait fr?');
});
