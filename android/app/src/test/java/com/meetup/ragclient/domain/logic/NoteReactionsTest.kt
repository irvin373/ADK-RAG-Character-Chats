package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.CharacterNote
import com.meetup.ragclient.domain.model.NoteKind
import com.meetup.ragclient.domain.model.NoteTone
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteReactionsTest {

    @Test
    fun `validateUserNote checks trimmed 1 to 100 char bounds`() {
        assertEquals(NoteValidationResult.Empty, validateUserNote(""))
        assertEquals(NoteValidationResult.Empty, validateUserNote("   \n\t "))
        assertFalse(isValidUserNote("   "))

        val exact100 = "a".repeat(100)
        assertEquals(NoteValidationResult.Valid(exact100), validateUserNote("  $exact100  "))
        assertTrue(isValidUserNote("  $exact100  "))

        val tooLong = "a".repeat(101)
        assertEquals(NoteValidationResult.TooLong(actualChars = 101), validateUserNote(tooLong))
        assertFalse(isValidUserNote(tooLong))

        // 100 emoji code points (200 UTF-16 code units) must pass Postgres char_length check.
        val hundredEmoji = "🔥".repeat(100)
        assertTrue(isValidUserNote(hundredEmoji))
    }

    @Test
    fun `trimNoteQuote trims and clamps to 300 chars matching chat validate`() {
        assertEquals("", trimNoteQuote(null))
        assertEquals("hi", trimNoteQuote("  hi  "))
        assertEquals(300, trimNoteQuote("x".repeat(400)).length)
        assertNull(noteQuoteOrNull("   "))
        assertEquals("abc", noteQuoteOrNull(" abc "))
    }

    @Test
    fun `formatNoteExpiryCountdown formats expired, sub-minute, minutes, and hours`() {
        val now = Instant.parse("2026-12-03T12:00:00Z")
        assertEquals("Expired", formatNoteExpiryCountdown(Instant.parse("2026-12-03T12:00:00Z"), now))
        assertEquals("Expired", formatNoteExpiryCountdown(Instant.parse("2026-12-03T11:59:00Z"), now))
        assertEquals("< 1m left", formatNoteExpiryCountdown(Instant.parse("2026-12-03T12:00:30Z"), now))
        assertEquals("45m left", formatNoteExpiryCountdown(Instant.parse("2026-12-03T12:45:00Z"), now))
        assertEquals("2h left", formatNoteExpiryCountdown(Instant.parse("2026-12-03T14:00:00Z"), now))
        assertEquals("23h 15m left", formatNoteExpiryCountdown(Instant.parse("2026-12-04T11:15:00Z"), now))
    }

    @Test
    fun `parseNoteTone and noteToneMeta cover all 7 tones`() {
        val expected = mapOf(
            "drama" to NoteTone.DRAMA,
            "PETTY" to NoteTone.PETTY,
            " romantic " to NoteTone.ROMANTIC,
            "awkward" to NoteTone.AWKWARD,
            "mundane" to NoteTone.MUNDANE,
            "funny" to NoteTone.FUNNY,
            "vulnerable" to NoteTone.VULNERABLE,
        )
        expected.forEach { (raw, tone) ->
            assertEquals(tone, parseNoteTone(raw))
            val meta = noteToneMeta(tone)
            assertEquals(tone, meta.tone)
            assertTrue(meta.label.isNotBlank())
        }
        assertNull(parseNoteTone(null))
        assertNull(parseNoteTone("unknown"))
    }

    @Test
    fun `formatCharacterNoteText formats text and music notes`() {
        val now = Instant.parse("2026-12-03T12:00:00Z")
        val textNote = CharacterNote(
            id = "n1",
            characterId = "c1",
            characterSlug = "edward",
            characterName = "Edward",
            kind = NoteKind.TEXT,
            body = "ledgers never sleep",
            postedAt = now,
            tone = NoteTone.MUNDANE,
        )
        assertEquals("ledgers never sleep", formatCharacterNoteText(textNote))

        val musicNote = textNote.copy(
            kind = NoteKind.MUSIC,
            body = null,
            songTitle = "After Hours",
            artist = "The Weeknd",
        )
        assertEquals("After Hours · The Weeknd", formatCharacterNoteText(musicNote))
    }
}
