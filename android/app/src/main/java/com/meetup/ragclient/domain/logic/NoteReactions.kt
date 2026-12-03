package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.CharacterNote
import com.meetup.ragclient.domain.model.NoteKind
import com.meetup.ragclient.domain.model.NoteTone
import kotlin.time.Duration
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant

const val MAX_USER_NOTE_CHARS = 100
const val MAX_NOTE_QUOTE_CHARS = 300

/** Validation outcome for "Your note" matching `post_my_note(p_body)` (1..100 trimmed chars). */
sealed interface NoteValidationResult {
    data class Valid(val normalizedBody: String) : NoteValidationResult
    data object Empty : NoteValidationResult
    data class TooLong(val actualChars: Int, val maxChars: Int = MAX_USER_NOTE_CHARS) : NoteValidationResult
}

/** Validates and trims a user note body against the 1..100 character server constraint. */
fun validateUserNote(raw: String): NoteValidationResult {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return NoteValidationResult.Empty
    val codePoints = trimmed.codePointCount(0, trimmed.length)
    return if (codePoints > MAX_USER_NOTE_CHARS) {
        NoteValidationResult.TooLong(actualChars = codePoints)
    } else {
        NoteValidationResult.Valid(normalizedBody = trimmed)
    }
}

/** Returns `true` when [raw] trims to 1..100 code points. */
fun isValidUserNote(raw: String): Boolean = validateUserNote(raw) is NoteValidationResult.Valid

/** Trims and truncates `note_quote` to 300 characters (`supabase/functions/chat/validate.ts`). */
fun trimNoteQuote(raw: String?): String = (raw ?: "").trim().take(MAX_NOTE_QUOTE_CHARS)

/** Returns a trimmed/truncated `note_quote` or `null` if blank. */
fun noteQuoteOrNull(raw: String?): String? = trimNoteQuote(raw).ifEmpty { null }

/** Formats remaining lifetime for a 24h note (`"23h 15m left"`, `"42m left"`, `"< 1m left"`, `"Expired"`). */
fun formatNoteExpiryCountdown(
    expiresAt: Instant,
    now: Instant = Clock.System.now(),
): String {
    val remaining: Duration = expiresAt - now
    if (remaining <= Duration.ZERO) return "Expired"
    val totalMinutes = remaining.inWholeMinutes
    if (totalMinutes < 1) return "< 1m left"
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours <= 0 -> "${minutes}m left"
        minutes == 0L -> "${hours}h left"
        else -> "${hours}h ${minutes}m left"
    }
}

/** Maps a raw database tone string (case-insensitive) to [NoteTone], or `null` if absent/unknown. */
fun parseNoteTone(raw: String?): NoteTone? {
    val normalized = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return when (normalized) {
        "drama" -> NoteTone.DRAMA
        "petty" -> NoteTone.PETTY
        "romantic" -> NoteTone.ROMANTIC
        "awkward" -> NoteTone.AWKWARD
        "mundane" -> NoteTone.MUNDANE
        "funny" -> NoteTone.FUNNY
        "vulnerable" -> NoteTone.VULNERABLE
        else -> null
    }
}

/** Visual metadata associated with a [NoteTone] pill/badge in the notes row & sheet. */
data class NoteToneMeta(
    val tone: NoteTone,
    val label: String,
    val badgeEmoji: String,
    val accentHex: Long,
)

/** Returns display metadata for each of the 7 server-defined note tones. */
fun noteToneMeta(tone: NoteTone): NoteToneMeta = when (tone) {
    NoteTone.DRAMA -> NoteToneMeta(tone, label = "Drama", badgeEmoji = "🎭", accentHex = 0xFFE5534B)
    NoteTone.PETTY -> NoteToneMeta(tone, label = "Petty", badgeEmoji = "💅", accentHex = 0xFFE88B38)
    NoteTone.ROMANTIC -> NoteToneMeta(tone, label = "Romantic", badgeEmoji = "💘", accentHex = 0xFFEC5B8E)
    NoteTone.AWKWARD -> NoteToneMeta(tone, label = "Awkward", badgeEmoji = "😬", accentHex = 0xFFD4A72C)
    NoteTone.MUNDANE -> NoteToneMeta(tone, label = "Mundane", badgeEmoji = "☕", accentHex = 0xFF7D8590)
    NoteTone.FUNNY -> NoteToneMeta(tone, label = "Funny", badgeEmoji = "😂", accentHex = 0xFF3FB950)
    NoteTone.VULNERABLE -> NoteToneMeta(tone, label = "Vulnerable", badgeEmoji = "🩹", accentHex = 0xFF8B7EF8)
}

/** Builds the display/quote text for either a text note or a music note. */
fun formatCharacterNoteText(note: CharacterNote): String = when (note.kind) {
    NoteKind.TEXT -> note.body.orEmpty().trim()
    NoteKind.MUSIC -> listOfNotNull(
        note.songTitle?.trim()?.takeIf { it.isNotEmpty() },
        note.artist?.trim()?.takeIf { it.isNotEmpty() },
    ).joinToString(" · ")
}
