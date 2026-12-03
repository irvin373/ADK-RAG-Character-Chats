package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ChatSegmentsTest {

    @Test
    fun `MOODS matches exact server allowlist`() {
        assertEquals(
            listOf(
                "curious",
                "playful",
                "guarded",
                "warm",
                "restless",
                "wounded",
                "cold",
                "amused",
                "conflicted",
            ),
            MOODS,
        )
    }

    @Test
    fun `extractMood returns an allowlisted mood and strips the tag`() {
        assertEquals(ExtractedMood(text = "hi", mood = null), extractMood("hi [mood:happy]"))
        assertEquals(ExtractedMood(text = "hi", mood = "warm"), extractMood("hi [mood:warm]"))
        assertEquals(ExtractedMood(text = "Fine.", mood = "guarded"), extractMood("Fine.\n\n[mood: Guarded]"))
    }

    @Test
    fun `an unknown mood tag yields null and never a mood`() {
        val r = extractMood("hello [mood:ecstatic]")
        assertNull(r.mood)
        assertFalse(Regex("mood").containsMatchIn(r.text))
        assertEquals("hello", r.text)
    }

    @Test
    fun `no tag yields null mood and trimmed text`() {
        assertEquals(ExtractedMood(text = "just text", mood = null), extractMood("  just text "))
    }

    @Test
    fun `parseSegments splits action and dialogue`() {
        assertEquals(
            listOf(
                MessageSegment(SegmentType.NARRATION, "He looks up, startled."),
                MessageSegment(SegmentType.DIALOGUE, "You came back."),
            ),
            parseSegments("*He looks up, startled.* You came back."),
        )
        assertEquals(
            listOf(
                MessageSegment(SegmentType.DIALOGUE, "Wait."),
                MessageSegment(SegmentType.NARRATION, "He catches your sleeve."),
                MessageSegment(SegmentType.DIALOGUE, "Please."),
            ),
            parseSegments("Wait. *He catches your sleeve.* Please."),
        )
        assertEquals(
            listOf(MessageSegment(SegmentType.DIALOGUE, "Consider it done.")),
            parseSegments("Consider it done."),
        )
    }

    @Test
    fun `parseSegments splits line breaks into separate bubbles`() {
        assertEquals(
            listOf(
                MessageSegment(SegmentType.DIALOGUE, "There is very little to know beyond ledgers."),
                MessageSegment(SegmentType.DIALOGUE, "If you are determined to waste time, tell me why."),
            ),
            parseSegments("There is very little to know beyond ledgers.\n\nIf you are determined to waste time, tell me why."),
        )
        assertEquals(
            listOf(
                MessageSegment(SegmentType.DIALOGUE, "Three days?!"),
                MessageSegment(SegmentType.DIALOGUE, "You cannot be serious."),
            ),
            parseSegments("Three days?!\nYou cannot be serious."),
        )
        assertEquals(
            listOf(
                MessageSegment(SegmentType.NARRATION, "He sets the quill down."),
                MessageSegment(SegmentType.DIALOGUE, "Must we?"),
                MessageSegment(SegmentType.DIALOGUE, "Ask me something better."),
            ),
            parseSegments("*He sets the quill down.* Must we?\n\nAsk me something better."),
        )
        val long = "You have a peculiar definition of entertainment, and I have a ledger to balance."
        assertEquals(
            listOf(MessageSegment(SegmentType.DIALOGUE, long)),
            parseSegments(long),
        )
    }

    @Test
    fun `parseSegments handles empty runs and unclosed asterisks`() {
        assertEquals(
            listOf(MessageSegment(SegmentType.NARRATION, "sighs")),
            parseSegments("  *sighs*  "),
        )
        assertEquals(emptyList<MessageSegment>(), parseSegments(""))
        assertEquals(
            listOf(MessageSegment(SegmentType.DIALOGUE, "You *really think so")),
            parseSegments("You *really think so"),
        )
    }

    @Test
    fun `parseSegments folds emphasis back into speech`() {
        assertEquals(
            listOf(MessageSegment(SegmentType.DIALOGUE, "Let's wind that back - nobody needs me that badly.")),
            parseSegments("Let's wind that back - nobody needs *me* that badly."),
        )
        assertEquals(
            listOf(
                MessageSegment(SegmentType.NARRATION, "He turns the rose."),
                MessageSegment(SegmentType.DIALOGUE, "They say it only blooms once."),
            ),
            parseSegments("*He turns the rose.* They say it only blooms once."),
        )
        assertEquals(
            listOf(
                MessageSegment(SegmentType.DIALOGUE, "Fine."),
                MessageSegment(SegmentType.NARRATION, "He sets the quill down slowly."),
            ),
            parseSegments("Fine. *He sets the quill down slowly.*"),
        )
        assertEquals(
            listOf(MessageSegment(SegmentType.DIALOGUE, "I never said that.")),
            parseSegments("I *never* said *that*."),
        )
    }
}
