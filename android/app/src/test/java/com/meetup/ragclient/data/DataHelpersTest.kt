package com.meetup.ragclient.data

import com.meetup.ragclient.domain.model.ChatError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DataHelpersTest {

    @Test
    fun `extractUserProfile prefers full_name and avatar_url and falls back to name and picture`() {
        val primary = extractUserProfile(
            id = "u1",
            email = "a@example.com",
            userMetadata = buildJsonObject {
                put("full_name", "Alex Morgan")
                put("name", "Alex")
                put("avatar_url", "https://cdn.example/a.png")
                put("picture", "https://cdn.example/p.png")
            },
        )
        assertEquals("Alex Morgan", primary.displayName)
        assertEquals("https://cdn.example/a.png", primary.avatarUrl)
        assertEquals("a@example.com", primary.email)

        val fallback = extractUserProfile(
            id = "u2",
            email = null,
            userMetadata = buildJsonObject {
                put("name", "Jordan")
                put("picture", "https://cdn.example/j.png")
                put("email", "jordan@example.com")
            },
        )
        assertEquals("Jordan", fallback.displayName)
        assertEquals("https://cdn.example/j.png", fallback.avatarUrl)
        assertEquals("jordan@example.com", fallback.email)
    }

    @Test
    fun `ImageScaling clamps long edge to 1280 while preserving aspect ratio`() {
        assertEquals(1280 to 960, ImageScaling.computeTargetSize(4000, 3000))
        assertEquals(640 to 1280, ImageScaling.computeTargetSize(1000, 2000))
        assertEquals(800 to 600, ImageScaling.computeTargetSize(800, 600))
        assertTrue(ImageScaling.computeSampleSize(4000, 3000) >= 2)
    }

    @Test
    fun `stripPartialMoodTag hides both complete and in-flight mood tags`() {
        assertEquals("hello", stripPartialMoodTag("hello [mood:warm]"))
        assertEquals("hello", stripPartialMoodTag("hello\n[mood:war"))
        assertEquals("hello", stripPartialMoodTag("hello [mood:"))
    }

    @Test
    fun `mapHttpEdgeError maps chat-image and auth codes accurately`() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(ChatError.ImageRefused, mapHttpEdgeError(422, """{"error":"image_refused"}""", json))
        assertEquals(ChatError.ReviewUnavailable, mapHttpEdgeError(503, """{"error":"review_unavailable"}""", json))
        assertEquals(ChatError.ImageTooLarge, mapHttpEdgeError(413, """{"error":"image_too_large"}""", json))
        assertEquals(ChatError.UnsupportedImageType, mapHttpEdgeError(415, """{"error":"unsupported_type"}""", json))
        assertEquals(ChatError.BadDimensions, mapHttpEdgeError(400, """{"error":"bad_dimensions"}""", json))
        assertEquals(ChatError.NotAuthenticated, mapHttpEdgeError(401, """{"error":"not_authenticated"}""", json))
    }
}
