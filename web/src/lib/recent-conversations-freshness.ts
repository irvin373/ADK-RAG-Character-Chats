// Port of android RecentConversationsFreshness.kt (V6).
import type { ConversationSummary } from '@/domain/models';

export interface ConversationsState {
  conversations: ConversationSummary[];
  isDirty: boolean;
  isLoading: boolean;
}

export const initialConversations: ConversationsState = { conversations: [], isDirty: true, isLoading: false };

const newestFirst = (list: ConversationSummary[]) =>
  [...list].sort((a, b) => Date.parse(b.last_message_at) - Date.parse(a.last_message_at));

export function applyFetchedConversations(
  state: ConversationsState,
  fetched: ConversationSummary[],
): ConversationsState {
  const conversations = newestFirst(fetched.filter((c) => c.last_message?.trim()));
  return { ...state, conversations, isDirty: false, isLoading: false };
}

export function markDirtyOnCompletedTurn(
  state: ConversationsState,
  turn: { sessionId: string; lastMessage: string; at: string },
): ConversationsState {
  const conversations = newestFirst(
    state.conversations.map((c) =>
      c.session_id === turn.sessionId ? { ...c, last_message: turn.lastMessage, last_message_at: turn.at } : c,
    ),
  );
  return { ...state, conversations, isDirty: true };
}

export function zeroUnread(state: ConversationsState, sessionId: string): ConversationsState {
  return {
    ...state,
    conversations: state.conversations.map((c) => (c.session_id === sessionId ? { ...c, unread_count: 0 } : c)),
  };
}

export function removeConversation(state: ConversationsState, sessionId: string): ConversationsState {
  return { ...state, conversations: state.conversations.filter((c) => c.session_id !== sessionId) };
}

export const shouldRefreshConversations = (state: ConversationsState) => state.isDirty && !state.isLoading;
