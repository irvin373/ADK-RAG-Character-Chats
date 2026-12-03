package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.ChatMessage
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ChatTurnCompletedTest {

    private val t1 = Instant.parse("2026-12-03T14:00:00Z")
    private val t2 = Instant.parse("2026-12-03T14:00:05Z")

    private fun optimisticUser() = ChatMessage(
        key = "local-turn-1",
        serverId = null,
        isPending = true,
        role = MessageRole.USER,
        segments = listOf(MessageSegment(SegmentType.DIALOGUE, "are you okay?")),
        rawText = "are you okay?",
        createdAt = t1,
    )

    @Test
    fun `keeps optimistic user message key when confirmed and appends assistant message`() {
        val user = optimisticUser()
        val assistantSegments = listOf(
            MessageSegment(SegmentType.NARRATION, "He looks away."),
            MessageSegment(SegmentType.DIALOGUE, "im fine"),
        )

        val merged = withCompletedTurn(
            messages = listOf(user),
            optimisticUserMessage = user,
            assistantMessageId = "asst-100",
            assistantSegments = assistantSegments,
            assistantRawText = "*He looks away.* im fine",
            confirmedUserServerId = "usr-100",
            completedAt = t2,
        )

        assertEquals(2, merged.size)
        assertEquals("local-turn-1", merged[0].key)
        assertEquals("usr-100", merged[0].serverId)
        assertFalse(merged[0].isPending)

        assertEquals("asst-100", merged[1].key)
        assertEquals("asst-100", merged[1].serverId)
        assertEquals(MessageRole.ASSISTANT, merged[1].role)
        assertEquals(assistantSegments, merged[1].segments)
    }

    @Test
    fun `re-adds user message if background refetch dropped it (V5)`() {
        val prior = ChatMessage(
            key = "open-1",
            serverId = "open-1",
            isPending = false,
            role = MessageRole.ASSISTANT,
            segments = listOf(MessageSegment(SegmentType.DIALOGUE, "say something")),
            rawText = "say something",
            createdAt = Instant.parse("2026-12-03T13:59:00Z"),
        )
        val droppedUser = optimisticUser()
        val assistantSegments = listOf(MessageSegment(SegmentType.DIALOGUE, "better now"))

        val merged = withCompletedTurn(
            messages = listOf(prior),
            optimisticUserMessage = droppedUser,
            assistantMessageId = "asst-200",
            assistantSegments = assistantSegments,
            completedAt = t2,
        )

        assertEquals(3, merged.size)
        assertEquals("open-1", merged[0].key)
        assertEquals("local-turn-1", merged[1].key)
        assertFalse(merged[1].isPending)
        assertEquals("asst-200", merged[2].serverId)
    }

    @Test
    fun `idempotent on replay`() {
        val user = optimisticUser()
        val segments = listOf(MessageSegment(SegmentType.DIALOGUE, "im fine"))

        val first = withCompletedTurn(
            messages = listOf(user),
            optimisticUserMessage = user,
            assistantMessageId = "asst-100",
            assistantSegments = segments,
            completedAt = t2,
        )
        val replayed = withCompletedTurn(
            messages = first,
            optimisticUserMessage = user,
            assistantMessageId = "asst-100",
            assistantSegments = segments,
            completedAt = t2,
        )

        assertEquals(2, replayed.size)
        assertEquals(first, replayed)
    }

    @Test
    fun `opening turn with null user message appends assistant reply once`() {
        val segments = listOf(MessageSegment(SegmentType.DIALOGUE, "you finally showed up"))
        val first = withCompletedTurn(
            messages = emptyList(),
            optimisticUserMessage = null,
            assistantMessageId = "open-1",
            assistantSegments = segments,
            completedAt = t2,
        )
        val second = withCompletedTurn(
            messages = first,
            optimisticUserMessage = null,
            assistantMessageId = "open-1",
            assistantSegments = segments,
            completedAt = t2,
        )

        assertEquals(1, second.size)
        assertEquals("open-1", second[0].serverId)
    }
}
