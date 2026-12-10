import type {
  ChatCharacter,
  ChatScenario,
  ChatSession,
  ConversationSummary,
  UploadedImage,
} from '@/domain/models';
import { resizeToJpegBase64 } from '@/lib/image-resize';
import { SseParser } from '@/lib/sse-parser';
import { callApi, supabase, unwrap } from './supabase-client';
import type { MessageRow, ThreadApi } from './thread-store';

export const threadApi: ThreadApi = {
  async loadThread(sessionId) {
    const db = supabase();
    const [view, meta, rows] = await Promise.all([
      db.from('chat_session_view').select('*').eq('id', sessionId).maybeSingle(),
      db.from('chat_sessions').select('last_read_at').eq('id', sessionId).maybeSingle(),
      db.from('chat_messages').select('*').eq('session_id', sessionId).order('created_at'),
    ]);
    const session = unwrap(view) as ChatSession | null;
    return {
      session: session && { ...session, last_read_at: unwrap(meta)?.last_read_at ?? null },
      rows: unwrap(rows) as MessageRow[],
    };
  },

  async *streamTurn(request) {
    const res = await callApi('chat', request);
    const reader = res.body!.pipeThrough(new TextDecoderStream()).getReader();
    const parser = new SseParser();
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      yield* parser.feed(value);
    }
    yield* parser.finish();
  },
};

export async function listCharacters() {
  return unwrap(
    await supabase().from('characters').select('*').eq('active', true).order('display_name'),
  ) as ChatCharacter[];
}

export async function listScenarios(characterId: string) {
  return unwrap(
    await supabase()
      .from('chat_scenarios')
      .select('*')
      .eq('character_id', characterId)
      .eq('active', true)
      .order('story_time_order'),
  ) as ChatScenario[];
}

/** Returns the session id. */
export async function startSession(characterId: string, scenarioId: string | null): Promise<string> {
  const data = unwrap(
    await supabase().rpc('start_chat_session', { p_character_id: characterId, p_scenario_id: scenarioId }),
  );
  const row = Array.isArray(data) ? data[0] : data;
  return typeof row === 'string' ? row : (row.session_id ?? row.id);
}

export async function recentConversations() {
  return unwrap(await supabase().rpc('recent_conversations')) as ConversationSummary[];
}

export async function markRead(sessionId: string) {
  unwrap(await supabase().rpc('mark_session_read', { p_session_id: sessionId }));
}

export async function deleteSession(sessionId: string) {
  unwrap(await supabase().rpc('delete_chat_session', { p_session_id: sessionId }));
}

export async function uploadImage(sessionId: string, file: Blob): Promise<UploadedImage> {
  const { base64, width, height } = await resizeToJpegBase64(file);
  const res = await callApi('chat-image', {
    session_id: sessionId,
    mime_type: 'image/jpeg',
    data: base64,
    width,
    height,
  });
  return res.json();
}

export async function signedImageUrl(path: string): Promise<string> {
  return unwrap(await supabase().storage.from('chat-images').createSignedUrl(path, 3600))!.signedUrl;
}

/** Insert only: users cannot read reports back, so no .select() (R4). */
export async function reportReply(sessionId: string, messageId: string, reason: string) {
  const { data } = await supabase().auth.getUser();
  if (!data.user) throw new Error('not_authenticated');
  unwrap(
    await supabase()
      .from('message_reports')
      .insert({ reporter_id: data.user.id, session_id: sessionId, message_id: messageId, reason: reason.trim() }),
  );
}

/** What the model received for one reply. Local debugging only. */
export interface DebugPrompt {
  system_prompt: string | null;
  input: string | null;
  output: string | null;
  model: string | null;
  finish_reason: string | null;
  latency_ms: number | null;
}

export async function debugPrompt(messageId: string): Promise<DebugPrompt> {
  const res = await callApi('debug-prompt', { message_id: messageId });
  return res.json();
}
