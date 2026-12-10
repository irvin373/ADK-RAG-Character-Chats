import { assertEquals } from 'jsr:@std/assert@1';
import { type DebugPromptDeps, debugPrompt } from './handler.ts';

const MESSAGE_ID = '11111111-1111-4111-8111-111111111111';
const GENERATION = {
  system_prompt: 'You are Edward.',
  input: 'hi',
  output: 'hey',
  model: 'm',
  finish_reason: 'STOP',
  latency_ms: 10,
};

function fakes(over: Partial<DebugPromptDeps> = {}) {
  const lookups: [string, string][] = [];
  const deps: DebugPromptDeps = {
    enabled: true,
    userId: 'user-1',
    findOwnReply: () => Promise.resolve({ turnId: 'turn-1' }),
    findGeneration: (turnId, userId) => {
      lookups.push([turnId, userId]);
      return Promise.resolve(GENERATION);
    },
    ...over,
  };
  return { deps, lookups };
}

const body = { message_id: MESSAGE_ID };

Deno.test('returns the logged prompt for the caller own reply', async () => {
  const f = fakes();
  assertEquals(await debugPrompt(body, f.deps), { status: 200, body: GENERATION });
  assertEquals(f.lookups, [['turn-1', 'user-1']]);
});

Deno.test('is off unless explicitly enabled, and reads nothing', async () => {
  const f = fakes({ enabled: false });
  assertEquals(await debugPrompt(body, f.deps), { status: 404, body: { error: 'debug_disabled' } });
  assertEquals(f.lookups, []);
});

Deno.test('rejects a caller without a user', async () => {
  const f = fakes({ userId: null });
  assertEquals(await debugPrompt(body, f.deps), { status: 401, body: { error: 'not_authenticated' } });
});

Deno.test('rejects a missing or malformed message id', async () => {
  for (const bad of [null, {}, { message_id: 'abc' }]) {
    assertEquals(await debugPrompt(bad, fakes().deps), { status: 400, body: { error: 'bad_request' } });
  }
});

Deno.test('never reads the log for a reply that is not the caller own', async () => {
  const f = fakes({ findOwnReply: () => Promise.resolve(null) });
  assertEquals(await debugPrompt(body, f.deps), { status: 404, body: { error: 'prompt_not_logged' } });
  assertEquals(f.lookups, []);
});

Deno.test('reports a reply with no logged generation', async () => {
  const f = fakes({ findGeneration: () => Promise.resolve(null) });
  assertEquals(await debugPrompt(body, f.deps), { status: 404, body: { error: 'prompt_not_logged' } });
});
