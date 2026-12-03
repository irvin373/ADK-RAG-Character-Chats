package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import org.junit.Assert.assertEquals
import org.junit.Test

class SseParserTest {

    @Test
    fun `parses full turn stream across arbitrary chunk boundaries`() {
        val wire = buildString {
            append(": keepalive\n")
            append("event: turn_started\r\n")
            append("data: {\"turn_id\":\"turn-1\",\"charged\":true,\"balance\":99,\"free_turn\":false}\r\n\r\n")
            append("event: segment_delta\n")
            append("data: {\"text\":\"*He pauses.* \"}\n\n")
            append("event: segment_delta\n")
            append("data: {\"text\":\"not now\"}\n\n")
            append("event: mood\n")
            append("data: {\"mood\":\"Guarded\"}\n\n")
            append("event: turn_completed\n")
            append(
                "data: {\"message_id\":\"msg-1\",\"charged\":false,\"balance\":5," +
                    "\"segments\":[{\"type\":\"narration\",\"text\":\"He pauses.\"}," +
                    "{\"type\":\"dialogue\",\"text\":\"not now\"}]}\n\n",
            )
        }

        // Split into irregular 5-char chunks to stress mid-line, mid-JSON, and mid-CRLF boundaries.
        val parser = SseParser()
        val events = mutableListOf<ChatSseEvent>()
        for (i in wire.indices step 5) {
            val end = (i + 5).coerceAtMost(wire.length)
            events += parser.feed(wire.substring(i, end))
        }
        events += parser.finish()

        assertEquals(
            listOf(
                ChatSseEvent.TurnStarted(turnId = "turn-1"),
                ChatSseEvent.SegmentDelta(text = "*He pauses.* "),
                ChatSseEvent.SegmentDelta(text = "not now"),
                ChatSseEvent.Mood(mood = "guarded"),
                ChatSseEvent.TurnCompleted(
                    messageId = "msg-1",
                    segments = listOf(
                        MessageSegment(SegmentType.NARRATION, "He pauses."),
                        MessageSegment(SegmentType.DIALOGUE, "not now"),
                    ),
                ),
            ),
            events,
        )
    }

    @Test
    fun `ignores non-allowlisted mood and parses turn_error`() {
        val wire = "" +
            "event: mood\ndata: {\"mood\":\"ecstatic\"}\n\n" +
            "event: turn_error\ndata: {\"error\":\"generation_failed\",\"detail\":\"timeout\"}\n\n"

        val parser = SseParser()
        val events = parser.feed(wire) + parser.finish()

        assertEquals(
            listOf(ChatSseEvent.TurnError(error = "generation_failed", detail = "timeout")),
            events,
        )
    }

    @Test
    fun `truncated json on mid-stream drop does not emit corrupted event`() {
        val parser = SseParser()
        val e1 = parser.feed("event: turn_started\ndata: {\"turn_id\":\"t1\"}\n\nevent: segment_delta\ndata: {\"text\":\"par")
        val e2 = parser.finish()

        assertEquals(listOf(ChatSseEvent.TurnStarted("t1")), e1)
        assertEquals(emptyList<ChatSseEvent>(), e2)
    }
}
