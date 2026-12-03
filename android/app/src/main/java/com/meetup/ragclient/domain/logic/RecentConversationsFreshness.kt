package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.ConversationSummary
import kotlinx.datetime.Instant

/** State holder for the Chats tab conversation list enforcing V6 freshness rules. */
data class RecentConversationsState(
    val conversations: List<ConversationSummary> = emptyList(),
    val isDirty: Boolean = true,
    val isLoading: Boolean = false,
)

/**
 * Omits empty threads (sessions without messages, per V6). If [messageCountBySession]
 * provides an explicit count for a session, counts `<= 0` are omitted; otherwise
 * entries with a blank `lastMessage` are omitted.
 */
fun omitEmptyThreads(
    conversations: List<ConversationSummary>,
    messageCountBySession: Map<String, Int> = emptyMap(),
): List<ConversationSummary> = conversations.filter { summary ->
    val explicitCount = messageCountBySession[summary.sessionId]
    if (explicitCount != null) {
        explicitCount > 0
    } else {
        summary.lastMessage.isNotBlank()
    }
}

/** Applies freshly fetched `recent_conversations()` results, omitting empty threads and clearing `isDirty`. */
fun applyFetchedConversations(
    state: RecentConversationsState,
    fetched: List<ConversationSummary>,
    messageCountBySession: Map<String, Int> = emptyMap(),
): RecentConversationsState = state.copy(
    conversations = omitEmptyThreads(fetched, messageCountBySession)
        .sortedByDescending { it.lastMessageAt },
    isDirty = false,
    isLoading = false,
)

/**
 * Marks the Chats list dirty after a turn completes (V6) so returning to Chats
 * refreshes the list (required for brand-new conversations to appear). When the
 * session is already listed, updates its preview and timestamp immediately too.
 */
fun markConversationsDirtyOnCompletedTurn(
    state: RecentConversationsState,
    sessionId: String? = null,
    lastMessage: String? = null,
    completedAt: Instant? = null,
): RecentConversationsState {
    if (sessionId == null || lastMessage == null || completedAt == null) {
        return state.copy(isDirty = true)
    }
    val updated = state.conversations.map { item ->
        if (item.sessionId == sessionId) {
            item.copy(
                lastMessage = lastMessage,
                lastMessageAt = completedAt,
            )
        } else {
            item
        }
    }.sortedByDescending { it.lastMessageAt }
    return state.copy(conversations = updated, isDirty = true)
}

/** Clears `unreadCount` for [sessionId] locally upon `markSessionRead`. */
fun zeroUnreadOnSessionRead(
    state: RecentConversationsState,
    sessionId: String,
): RecentConversationsState = state.copy(
    conversations = state.conversations.map { item ->
        if (item.sessionId == sessionId) item.copy(unreadCount = 0) else item
    },
)

/** Removes [sessionId] immediately after `delete_chat_session`. */
fun removeConversationOnDelete(
    state: RecentConversationsState,
    sessionId: String,
): RecentConversationsState = state.copy(
    conversations = state.conversations.filterNot { it.sessionId == sessionId },
)

/** Returns `true` when the Chats list should refetch from the backend. */
fun shouldRefreshConversations(state: RecentConversationsState): Boolean =
    state.isDirty && !state.isLoading
