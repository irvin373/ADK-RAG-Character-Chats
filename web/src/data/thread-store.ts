// State of one conversation. No React or Supabase here, so the invariants are testable.
import type { ChatMessage, ChatSession, MessageSegment, UploadedImage } from '@/domain/models';
import { extractMood, parseSegments } from '@/lib/chat-segments';
import { withCompletedTurn } from '@/lib/chat-turn-completed';
import { noteQuoteOrNull } from '@/lib/note-reactions';
import type { ChatSseEvent } from '@/lib/sse-parser';

/** Body of `POST /functions/v1/chat` (supabase/functions/chat/validate.ts). */
export interface TurnRequest {
  session_id: string;
  message: string;
  client_turn_id: string;
  opening: boolean;
  note_quote: string;
  attachment_path: string | null;
  attachment_width: number | null;
  attachment_height: number | null;
}

/** Row of `chat_messages`. */
export interface MessageRow {
  id: string;
  turn_id: string | null;
  role: 'user' | 'assistant';
  raw_text: string;
  segments_json: MessageSegment[] | null;
  attachment_path?: string | null;
  attachment_width?: number | null;
  attachment_height?: number | null;
  created_at: string;
}

export interface ThreadApi {
  loadThread(sessionId: string): Promise<{ session: ChatSession | null; rows: MessageRow[] }>;
  streamTurn(request: TurnRequest): AsyncIterable<ChatSseEvent>;
}

export interface SendInput {
  message: string;
  opening?: boolean;
  noteQuote?: string | null;
  attachment?: UploadedImage | null;
}

export interface ThreadState {
  session: ChatSession | null;
  messages: ChatMessage[];
  isLoaded: boolean;
  isRefreshing: boolean;
  isStreaming: boolean;
  streamingText: string;
  mood: string | null;
  failedTurn: (SendInput & { clientTurnId: string; userKey: string | null; error: string }) | null;
  error: string | null;
}

const initial: ThreadState = {
  session: null,
  messages: [],
  isLoaded: false,
  isRefreshing: false,
  isStreaming: false,
  streamingText: '',
  mood: null,
  failedTurn: null,
  error: null,
};

const MATCH_WINDOW_MS = 30_000;
// The mood tag arrives in pieces at the end of the stream; hide it as it forms.
const PARTIAL_MOOD_TAG = /\[(m(o(o(d(:[^\]]*\]?)?)?)?)?)?\s*$/;

/** Server rows replace local entries while keeping each local key (V2, V4). */
function reconcile(local: ChatMessage[], rows: MessageRow[], turnKeys: Map<string, string>): ChatMessage[] {
  const unused = new Set(local);
  const merged = rows.map((row) => {
    const turnKey = row.role === 'user' && row.turn_id ? turnKeys.get(row.turn_id) : undefined;
    const match = [...unused].find(
      (m) =>
        m.serverId === row.id ||
        (turnKey !== undefined && m.key === turnKey) ||
        (m.serverId === null &&
          m.role === row.role &&
          m.rawText === row.raw_text &&
          Math.abs(Date.parse(m.createdAt) - Date.parse(row.created_at)) < MATCH_WINDOW_MS),
    );
    if (match) unused.delete(match);
    return {
      key: match?.key ?? row.id,
      serverId: row.id,
      isPending: false,
      role: row.role,
      segments: row.segments_json ?? [],
      rawText: row.raw_text,
      attachmentPath: row.attachment_path,
      attachmentWidth: row.attachment_width,
      attachmentHeight: row.attachment_height,
      noteQuote: match?.noteQuote,
      createdAt: row.created_at,
    };
  });
  // Local messages the server does not have yet stay at the end.
  return [...merged, ...[...unused].filter((m) => m.serverId === null)];
}

export function createThreadStore(
  sessionId: string,
  api: ThreadApi,
  newId: () => string = () => crypto.randomUUID(),
) {
  let state = initial;
  const listeners = new Set<() => void>();
  const turnKeys = new Map<string, string>(); // turn_id -> local user key

  const set = (patch: Partial<ThreadState>) => {
    state = { ...state, ...patch };
    listeners.forEach((listener) => listener());
  };

  async function load() {
    if (state.isStreaming || state.isRefreshing) return;
    set({ isRefreshing: true, error: null });
    try {
      const { session, rows } = await api.loadThread(sessionId);
      // A turn may have started while the fetch was in flight (V4).
      if (state.isStreaming) return set({ isRefreshing: false });
      set({
        session: session ?? state.session,
        messages: reconcile(state.messages, rows, turnKeys),
        mood: session?.mood ?? state.mood,
        isLoaded: true,
        isRefreshing: false,
      });
    } catch (error) {
      set({ isRefreshing: false, error: (error as Error).message });
    }
  }

  async function run(input: SendInput, clientTurnId: string, user: ChatMessage | null) {
    set({ isStreaming: true, streamingText: '', failedTurn: null, error: null });
    let raw = '';
    let failure: string | null = 'stream_interrupted';
    try {
      const events = api.streamTurn({
        session_id: sessionId,
        message: input.message,
        client_turn_id: clientTurnId,
        opening: !!input.opening,
        note_quote: input.noteQuote ?? '',
        attachment_path: input.attachment?.path ?? null,
        attachment_width: input.attachment?.width ?? null,
        attachment_height: input.attachment?.height ?? null,
      });
      for await (const event of events) {
        if (event.type === 'turn_started' && user) turnKeys.set(event.turnId, user.key);
        else if (event.type === 'segment_delta') {
          raw += event.text;
          set({ streamingText: raw.replace(PARTIAL_MOOD_TAG, '').trimEnd() });
        } else if (event.type === 'mood') set({ mood: event.mood });
        else if (event.type === 'turn_completed') {
          failure = null;
          set({
            messages: withCompletedTurn(state.messages, {
              optimisticUserMessage: user,
              assistantMessageId: event.messageId,
              assistantSegments: event.segments,
              assistantRawText: extractMood(raw).text,
            }),
          });
        } else if (event.type === 'turn_error') failure = event.error;
      }
    } catch (error) {
      failure = (error as Error).message;
    }
    set({
      isStreaming: false,
      streamingText: '',
      failedTurn: failure
        ? { ...input, clientTurnId, userKey: user?.key ?? null, error: failure }
        : null,
    });
  }

  async function send(input: SendInput) {
    const message = input.message.trim();
    const noteQuote = noteQuoteOrNull(input.noteQuote);
    if (state.isStreaming) return;
    // Automatic sends wait for a settled thread (V3).
    if ((input.opening || noteQuote) && (!state.isLoaded || state.isRefreshing)) return;
    if (!input.opening && !message && !input.attachment) return;

    const clientTurnId = newId();
    const user: ChatMessage | null = input.opening
      ? null
      : {
          key: `local-${clientTurnId}`,
          serverId: null,
          isPending: true,
          role: 'user',
          segments: message ? [{ type: 'dialogue', text: message }] : [],
          rawText: message,
          attachmentPath: input.attachment?.path,
          attachmentWidth: input.attachment?.width,
          attachmentHeight: input.attachment?.height,
          noteQuote,
          createdAt: new Date().toISOString(),
        };
    if (user) set({ messages: [...state.messages, user] });
    await run({ ...input, message, noteQuote }, clientTurnId, user);
  }

  /** Same client_turn_id, so the server never counts or answers the turn twice (V1). */
  async function retry() {
    const failed = state.failedTurn;
    if (!failed || state.isStreaming) return;
    const user = state.messages.find((m) => m.key === failed.userKey) ?? null;
    await run(failed, failed.clientTurnId, user);
  }

  return {
    getState: () => state,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => void listeners.delete(listener);
    },
    load,
    send,
    retry,
    /** Live preview of the reply while it streams. */
    streamingSegments: () => parseSegments(state.streamingText),
  };
}

export type ThreadStore = ReturnType<typeof createThreadStore>;
