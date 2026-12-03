package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.ConversationSummary
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentConversationsFreshnessTest {

    private val t1 = Instant.parse("2026-12-03T10:00:00Z")
    private val t2 = Instant.parse("2026-12-03T11:00:00Z")
    private val t3 = Instant.parse("2026-12-03T12:00:00Z")

    private fun summary(id: String, msg: String, at: Instant, unread: Int = 0) = ConversationSummary(
        sessionId = id,
        characterId = "c-$id",
        characterSlug = "slug-$id",
        characterName = "Char $id",
        lastMessage = msg,
        lastMessageAt = at,
        unreadCount = unread,
    )

    @Test
    fun `omits empty threads and clears dirty flag on fetch`() {
        val fetched = listOf(
            summary("s1", "hello", t1),
            summary("s2", "   ", t2),
            summary("s3", "later", t3, unread = 2),
        )
        val result = applyFetchedConversations(
            state = RecentConversationsState(isDirty = true, isLoading = true),
            fetched = fetched,
        )

        assertFalse(result.isDirty)
        assertFalse(result.isLoading)
        assertEquals(listOf("s3", "s1"), result.conversations.map { it.sessionId })

        val filteredByCount = omitEmptyThreads(
            conversations = listOf(summary("s1", "hello", t1), summary("s4", "stale", t2)),
            messageCountBySession = mapOf("s4" to 0),
        )
        assertEquals(listOf("s1"), filteredByCount.map { it.sessionId })
    }

    @Test
    fun `marks dirty on completed turn so new threads trigger refresh`() {
        val clean = RecentConversationsState(
            conversations = listOf(summary("s1", "old", t1)),
            isDirty = false,
        )
        assertFalse(shouldRefreshConversations(clean))

        val afterNewThreadTurn = markConversationsDirtyOnCompletedTurn(clean)
        assertTrue(afterNewThreadTurn.isDirty)
        assertTrue(shouldRefreshConversations(afterNewThreadTurn))

        val afterExistingUpdate = markConversationsDirtyOnCompletedTurn(
            state = clean,
            sessionId = "s1",
            lastMessage = "brand new reply",
            completedAt = t3,
        )
        assertTrue(afterExistingUpdate.isDirty)
        assertEquals("brand new reply", afterExistingUpdate.conversations.first().lastMessage)
    }

    @Test
    fun `zeroes unread on markSessionRead and removes on delete`() {
        val initial = RecentConversationsState(
            conversations = listOf(
                summary("s1", "hi", t2, unread = 3),
                summary("s2", "yo", t1, unread = 1),
            ),
            isDirty = false,
        )

        val read = zeroUnreadOnSessionRead(initial, "s1")
        assertEquals(0, read.conversations.first { it.sessionId == "s1" }.unreadCount)
        assertEquals(1, read.conversations.first { it.sessionId == "s2" }.unreadCount)

        val deleted = removeConversationOnDelete(read, "s1")
        assertEquals(listOf("s2"), deleted.conversations.map { it.sessionId })
    }
}
