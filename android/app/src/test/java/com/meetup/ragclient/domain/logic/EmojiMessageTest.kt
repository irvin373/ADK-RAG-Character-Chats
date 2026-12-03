package com.meetup.ragclient.domain.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiMessageTest {

    @Test
    fun `accepts 1 to 3 basic and VS-16 emoji`() {
        assertTrue(isEmojiOnlyMessage("🔥"))
        assertTrue(isEmojiOnlyMessage("❤️")) // U+2764 + U+FE0F
        assertTrue(isEmojiOnlyMessage("❤")) // bare U+2764 from COMMON_EMOJI
        assertTrue(isEmojiOnlyMessage("✨ 😍"))
        assertTrue(isEmojiOnlyMessage("😂 💕 🔥"))
        assertEquals(3, countEmojiClusters("😂 💕 🔥"))
    }

    @Test
    fun `accepts ZWJ family, couples, and skin tone modifiers as single clusters`() {
        assertTrue(isEmojiOnlyMessage("👨‍👩‍👧‍👦"))
        assertEquals(1, countEmojiClusters("👨‍👩‍👧‍👦"))

        assertTrue(isEmojiOnlyMessage("👩🏽‍❤️‍💋‍👨🏻"))
        assertEquals(1, countEmojiClusters("👩🏽‍❤️‍💋‍👨🏻"))

        assertTrue(isEmojiOnlyMessage("👋🏽 👍🏿 🙌🏻"))
        assertEquals(3, countEmojiClusters("👋🏽 👍🏿 🙌🏻"))
    }

    @Test
    fun `accepts flags and keycaps up to 3`() {
        assertTrue(isEmojiOnlyMessage("🇺🇸"))
        assertTrue(isEmojiOnlyMessage("1️⃣ 2️⃣"))
        assertEquals(2, countEmojiClusters("1️⃣ 2️⃣"))
    }

    @Test
    fun `rejects 4 or more emoji clusters`() {
        assertFalse(isEmojiOnlyMessage("🔥😍😂✨"))
        assertFalse(isEmojiOnlyMessage("👨‍👩‍👧‍👦 👋🏽 ❤️ ✨"))
        assertEquals(4, countEmojiClusters("🔥😍😂✨"))
    }

    @Test
    fun `rejects blank strings, plain text, punctuation, and digits`() {
        assertFalse(isEmojiOnlyMessage(""))
        assertFalse(isEmojiOnlyMessage("   \n  "))
        assertFalse(isEmojiOnlyMessage("hello"))
        assertFalse(isEmojiOnlyMessage("🔥 nice"))
        assertFalse(isEmojiOnlyMessage("123"))
        assertFalse(isEmojiOnlyMessage("1"))
        assertFalse(isEmojiOnlyMessage("*sighs*"))
        assertFalse(isEmojiOnlyMessage("❤️!"))
        assertNull(countEmojiClusters("123"))
        assertNull(countEmojiClusters("❤ hi"))
    }

    @Test
    fun `rejects text-presentation VS-15 and malformed ZWJ`() {
        assertFalse(isEmojiOnlyMessage("\u2764\uFE0E"))
        assertFalse(isEmojiOnlyMessage("👨\u200D"))
    }
}
