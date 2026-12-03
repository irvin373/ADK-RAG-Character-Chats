package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType

/**
 * Allowlisted mood slugs accepted by the chat header and SSE `mood` events.
 * Exact 1:1 port of `MOODS` in `supabase/functions/_shared/chat-prompt.ts`.
 */
val MOODS: List<String> = listOf(
    "curious",
    "playful",
    "guarded",
    "warm",
    "restless",
    "wounded",
    "cold",
    "amused",
    "conflicted",
)

private val MOODS_SET: Set<String> = MOODS.toSet()

private val MOOD_TAG_REGEX = Regex("\\[mood:\\s*([a-zA-Z]+)\\s*\\]\\s*$")
private val ASTERISK_RUN_REGEX = Regex("\\*([^*]+)\\*")
private val STARTS_LINE_REGEX = Regex("(^|\\n)\\s*$")
private val WHITESPACE_REGEX = Regex("\\s+")
private val NEWLINE_RUN_REGEX = Regex("\\n+")

/** Result of [extractMood]: cleaned reply text and optional allowlisted mood slug. */
data class ExtractedMood(
    val text: String,
    val mood: String?,
)

/**
 * Strips a trailing `[mood:x]` tag from [raw] and returns the cleaned text
 * alongside an allowlisted lowercase mood slug, or `null` when absent or unlisted.
 */
fun extractMood(raw: String): ExtractedMood {
    val match = MOOD_TAG_REGEX.find(raw) ?: return ExtractedMood(text = raw.trim(), mood = null)
    val candidate = match.groupValues[1].lowercase()
    return ExtractedMood(
        text = raw.substring(0, match.range.first).trim(),
        mood = candidate.takeIf { it in MOODS_SET },
    )
}

/**
 * Splits `*asterisked*` action clauses from spoken dialogue so the UI can
 * render narration lines separately from speech bubbles, while folding short
 * mid-sentence emphasis (`< 3` words) back into the surrounding sentence.
 */
fun parseSegments(raw: String): List<MessageSegment> {
    val segments = mutableListOf<MessageSegment>()
    var last = 0
    val pending = StringBuilder()

    fun push(type: SegmentType, text: String) {
        if (type == SegmentType.NARRATION) {
            val trimmed = text.trim()
            if (trimmed.isNotEmpty()) {
                segments.add(MessageSegment(type = type, text = trimmed))
            }
            return
        }
        for (part in text.split(NEWLINE_RUN_REGEX)) {
            val trimmed = part.trim()
            if (trimmed.isNotEmpty()) {
                segments.add(MessageSegment(type = type, text = trimmed))
            }
        }
    }

    for (match in ASTERISK_RUN_REGEX.findAll(raw)) {
        val before = raw.substring(last, match.range.first)
        val inner = match.groupValues[1]
        val startsLine = STARTS_LINE_REGEX.containsMatchIn(before)
        val words = inner.trim().split(WHITESPACE_REGEX).size
        if (!startsLine && words < 3) {
            pending.append(before).append(inner)
            last = match.range.last + 1
            continue
        }
        push(SegmentType.DIALOGUE, pending.toString() + before)
        pending.clear()
        push(SegmentType.NARRATION, inner)
        last = match.range.last + 1
    }

    push(SegmentType.DIALOGUE, pending.toString() + raw.substring(last))
    return segments
}
