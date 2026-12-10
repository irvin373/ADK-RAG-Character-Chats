// Debug view of what was sent to the model for one reply.
//
// The prompt holds things the player must not normally see (what a character is
// hiding, retrieved canon, memories), so this is off unless DEBUG_PROMPTS=true
// and only ever answers for the caller's own conversation.

export interface Generation {
  system_prompt: string | null;
  input: string | null;
  output: string | null;
  model: string | null;
  finish_reason: string | null;
  latency_ms: number | null;
}

export interface DebugPromptDeps {
  enabled: boolean;
  userId: string | null;
  /** The reply, read as the caller so row security decides ownership. */
  findOwnReply: (messageId: string) => Promise<{ turnId: string } | null>;
  findGeneration: (turnId: string, userId: string) => Promise<Generation | null>;
}

export type DebugPromptResult =
  | { status: 200; body: Generation }
  | { status: 400 | 401 | 404; body: { error: string } };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const fail = (status: 400 | 401 | 404, error: string): DebugPromptResult => ({ status, body: { error } });

export async function debugPrompt(body: unknown, deps: DebugPromptDeps): Promise<DebugPromptResult> {
  if (!deps.enabled) return fail(404, 'debug_disabled');
  if (!deps.userId) return fail(401, 'not_authenticated');

  const messageId = (body as { message_id?: unknown } | null)?.message_id;
  if (typeof messageId !== 'string' || !UUID.test(messageId)) return fail(400, 'bad_request');

  const reply = await deps.findOwnReply(messageId);
  if (!reply) return fail(404, 'prompt_not_logged');

  const generation = await deps.findGeneration(reply.turnId, deps.userId);
  return generation ? { status: 200, body: generation } : fail(404, 'prompt_not_logged');
}
