package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.ChatMessage
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRowsTest {

    private val tz = TimeZone.UTC
    private val now = Instant.parse("2026-12-03T16:00:00Z")

    @Test
    fun `builds DayStamp, NoteQuote, ImageBubble, NarrationLine, EmojiBubble, MessageBubble, and SeenMark`() {
        val messages = listOf(
            ChatMessage(
                key = "k-user-1",
                serverId = "srv-u1",
                isPending = false,
                role = MessageRole.USER,
                segments = listOf(MessageSegment(SegmentType.DIALOGUE, "was that about me?")),
                rawText = "was that about me?",
                noteQuote = "someone forgot the ledger again",
                attachmentPath = "u1/s1/pic.jpg",
                attachmentWidth = 800,
                attachmentHeight = 600,
                createdAt = Instant.parse("2026-12-02T12:00:00Z"),
            ),
            ChatMessage(
                key = "k-asst-1",
                serverId = "srv-a1",
                isPending = false,
                role = MessageRole.ASSISTANT,
                segments = listOf(
                    MessageSegment(SegmentType.NARRATION, "He glances up."),
                    MessageSegment(SegmentType.DIALOGUE, "bold of u to assume"),
                    MessageSegment(SegmentType.DIALOGUE, "🙄"),
                ),
                rawText = "*He glances up.* bold of u to assume\n🙄",
                createdAt = Instant.parse("2026-12-03T12:00:00Z"),
            ),
        )

        val rows = buildChatRows(messages, lastReadAt = null, now = now, timeZone = tz)

        assertEquals(
            listOf(
                ChatRow.DayStamp("day:2026-12-02", "Yesterday", Instant.parse("2026-12-02T12:00:00Z")),
                ChatRow.NoteQuote("k-user-1:note", "k-user-1", "someone forgot the ledger again", isFromUser = true),
                ChatRow.ImageBubble(
                    rowKey = "k-user-1:image",
                    messageKey = "k-user-1",
                    serverId = "srv-u1",
                    isPending = false,
                    role = MessageRole.USER,
                    attachmentPath = "u1/s1/pic.jpg",
                    width = 800,
                    height = 600,
                    createdAt = Instant.parse("2026-12-02T12:00:00Z"),
                ),
                ChatRow.MessageBubble(
                    rowKey = "k-user-1:seg:0",
                    messageKey = "k-user-1",
                    serverId = "srv-u1",
                    isPending = false,
                    role = MessageRole.USER,
                    text = "was that about me?",
                    isFirstInGroup = true,
                    isLastInGroup = true,
                    createdAt = Instant.parse("2026-12-02T12:00:00Z"),
                ),
                ChatRow.SeenMark("k-user-1:seen", "k-user-1"),
                ChatRow.DayStamp("day:2026-12-03", "Today", Instant.parse("2026-12-03T12:00:00Z")),
                ChatRow.NarrationLine(
                    rowKey = "k-asst-1:seg:0",
                    messageKey = "k-asst-1",
                    serverId = "srv-a1",
                    isPending = false,
                    text = "He glances up.",
                ),
                ChatRow.MessageBubble(
                    rowKey = "k-asst-1:seg:1",
                    messageKey = "k-asst-1",
                    serverId = "srv-a1",
                    isPending = false,
                    role = MessageRole.ASSISTANT,
                    text = "bold of u to assume",
                    isFirstInGroup = true,
                    isLastInGroup = true,
                    createdAt = Instant.parse("2026-12-03T12:00:00Z"),
                ),
                ChatRow.EmojiBubble(
                    rowKey = "k-asst-1:seg:2",
                    messageKey = "k-asst-1",
                    serverId = "srv-a1",
                    isPending = false,
                    role = MessageRole.ASSISTANT,
                    text = "🙄",
                    createdAt = Instant.parse("2026-12-03T12:00:00Z"),
                ),
            ),
            rows,
        )
    }

    @Test
    fun `V2 rowKey derives strictly from message key and stays identical after server confirmation`() {
        val pending = ChatMessage(
            key = "local-turn-42",
            serverId = null,
            isPending = true,
            role = MessageRole.USER,
            segments = listOf(MessageSegment(SegmentType.DIALOGUE, "hello")),
            rawText = "hello",
            createdAt = Instant.parse("2026-12-03T15:00:00Z"),
        )
        val confirmed = pending.copy(serverId = "srv-999", isPending = false)

        val pendingKeys = buildChatRows(listOf(pending), now = now, timeZone = tz).map { it.rowKey }
        val confirmedKeys = buildChatRows(listOf(confirmed), now = now, timeZone = tz).map { it.rowKey }

        assertEquals(pendingKeys, confirmedKeys)
        assertTrue(confirmedKeys.none { it.contains("srv-999") })
    }

    @Test
    fun `SeenMark shown after confirmed user message when thread read, omitted when pending or unread without reply`() {
        val t1 = Instant.parse("2026-12-03T14:00:00Z")
        val pendingUser = ChatMessage(
            key = "local-1",
            serverId = null,
            isPending = true,
            role = MessageRole.USER,
            segments = listOf(MessageSegment(SegmentType.DIALOGUE, "hey")),
            rawText = "hey",
            createdAt = t1,
        )
        assertFalse(buildChatRows(listOf(pendingUser), lastReadAt = now, now = now, timeZone = tz).any { it is ChatRow.SeenMark })

        val confirmedUser = pendingUser.copy(serverId = "srv-1", isPending = false)
        assertFalse(buildChatRows(listOf(confirmedUser), lastReadAt = null, now = now, timeZone = tz).any { it is ChatRow.SeenMark })
        assertTrue(buildChatRows(listOf(confirmedUser), lastReadAt = t1, now = now, timeZone = tz).any { it is ChatRow.SeenMark })

        // Prior assistant message (an opening) does NOT trigger SeenMark for a later unread user message.
        val openingPlusUser = listOf(
            ChatMessage(
                key = "open-1",
                serverId = "open-1",
                isPending = false,
                role = MessageRole.ASSISTANT,
                segments = listOf(MessageSegment(SegmentType.DIALOGUE, "you're late")),
                rawText = "you're late",
                createdAt = Instant.parse("2026-12-03T13:00:00Z"),
            ),
            confirmedUser,
        )
        assertFalse(buildChatRows(openingPlusUser, lastReadAt = Instant.parse("2026-12-03T13:30:00Z"), now = now, timeZone = tz).any { it is ChatRow.SeenMark })
    }
}
