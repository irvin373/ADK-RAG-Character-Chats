package com.meetup.ragclient.domain.logic

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationTimeTest {

    private val tz = TimeZone.UTC
    private val now = Instant.parse("2026-12-03T15:30:00Z")

    @Test
    fun `formatRelativeConversationTime formats seconds, minutes, hours, yesterday, weekday, and dates`() {
        assertEquals("now", formatRelativeConversationTime(Instant.parse("2026-12-03T15:29:40Z"), now, tz))
        assertEquals("12m", formatRelativeConversationTime(Instant.parse("2026-12-03T15:18:00Z"), now, tz))
        assertEquals("4h", formatRelativeConversationTime(Instant.parse("2026-12-03T11:30:00Z"), now, tz))
        assertEquals("Yesterday", formatRelativeConversationTime(Instant.parse("2026-12-02T22:00:00Z"), now, tz))
        assertEquals("Tue", formatRelativeConversationTime(Instant.parse("2026-12-01T12:00:00Z"), now, tz))
        assertEquals("Nov 18", formatRelativeConversationTime(Instant.parse("2026-11-18T12:00:00Z"), now, tz))
        assertEquals("Nov 18, 2025", formatRelativeConversationTime(Instant.parse("2025-11-18T12:00:00Z"), now, tz))
    }

    @Test
    fun `formatThreadDayStamp respects injectable timezone and day boundaries`() {
        assertEquals("Today", formatThreadDayStamp(Instant.parse("2026-12-03T01:00:00Z"), now, tz))
        assertEquals("Yesterday", formatThreadDayStamp(Instant.parse("2026-12-02T23:59:59Z"), now, tz))
        assertEquals("Tuesday", formatThreadDayStamp(Instant.parse("2026-12-01T10:00:00Z"), now, tz))
        assertEquals("Wed, Nov 18", formatThreadDayStamp(Instant.parse("2026-11-18T10:00:00Z"), now, tz))
        assertEquals("Nov 18, 2025", formatThreadDayStamp(Instant.parse("2025-11-18T10:00:00Z"), now, tz))

        // 2026-12-03T01:00:00Z in America/New_York (UTC-5) is 2026-12-02T20:00:00-05:00 -> Yesterday!
        val ny = TimeZone.of("America/New_York")
        assertEquals(
            "Yesterday",
            formatThreadDayStamp(Instant.parse("2026-12-03T01:00:00Z"), now, ny),
        )
    }
}
