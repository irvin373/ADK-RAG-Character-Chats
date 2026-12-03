package com.meetup.ragclient.data

import com.meetup.ragclient.domain.logic.SseParser
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.ChatMessage
import com.meetup.ragclient.domain.model.ChatSession
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `chat_session_view 10-column JSON decodes into ChatSession with null createdAt and lastReadAt`() {
        val raw = """
            {
              "id": "11111111-1111-1111-1111-111111111111",
              "user_id": "22222222-2222-2222-2222-222222222222",
              "character_id": "33333333-3333-3333-3333-333333333333",
              "scenario_id": null,
              "version_id": "44444444-4444-4444-4444-444444444444",
              "state": "active",
              "updated_at": "2026-12-03T12:00:00Z",
              "mood": "curious",
              "mood_label": "Feeling curious",
              "mood_dot": "#34C759"
            }
        """.trimIndent()

        val decoded = SseParser.defaultJson.decodeFromString<ChatSession>(raw)

        assertEquals("11111111-1111-1111-1111-111111111111", decoded.id)
        assertEquals("22222222-2222-2222-2222-222222222222", decoded.userId)
        assertEquals("33333333-3333-3333-3333-333333333333", decoded.characterId)
        assertNull(decoded.scenarioId)
        assertEquals("44444444-4444-4444-4444-444444444444", decoded.versionId)
        assertEquals("active", decoded.state)
        assertEquals(Instant.parse("2026-12-03T12:00:00Z"), decoded.updatedAt)
        assertEquals("curious", decoded.mood)
        assertEquals("Feeling curious", decoded.moodLabel)
        assertEquals("#34C759", decoded.moodDot)
        assertNull(decoded.createdAt)
        assertNull(decoded.lastReadAt)
        assertNull(decoded.title)
    }

    @Test
    fun `reconcileThreadMessages deduplicates optimistic user bubbles by turnId or payload and preserves V2 key`() {
        val pendingByTurnId = ChatMessage(
            key = "local-ctid-1",
            serverId = null,
            isPending = true,
            role = MessageRole.USER,
            segments = listOf(MessageSegment(SegmentType.DIALOGUE, "hey")),
            rawText = "hey",
            noteQuote = "quiet night",
            createdAt = Instant.parse("2026-12-03T12:00:10Z"),
        )
        val pendingByPayload = ChatMessage(
            key = "local-ctid-2",
            serverId = null,
            isPending = true,
            role = MessageRole.USER,
            segments = listOf(MessageSegment(SegmentType.DIALOGUE, "still there?")),
            rawText = "still there?",
            attachmentPath = "u1/s1/img.jpg",
            createdAt = Instant.parse("2026-12-03T12:01:10Z"),
        )
        val unpersistedPending = ChatMessage(
            key = "local-ctid-3",
            serverId = null,
            isPending = true,
            role = MessageRole.USER,
            segments = listOf(MessageSegment(SegmentType.DIALOGUE, "offline draft")),
            rawText = "offline draft",
            createdAt = Instant.parse("2026-12-03T12:02:00Z"),
        )

        val rows = listOf(
            ChatMessageRowDto(
                id = "srv-msg-1",
                sessionId = "s1",
                turnId = "srv-turn-1",
                role = MessageRole.USER,
                rawText = "hey",
                noteQuote = "quiet night",
                createdAt = Instant.parse("2026-12-03T12:00:11Z"),
            ),
            ChatMessageRowDto(
                id = "srv-msg-2",
                sessionId = "s1",
                turnId = "srv-turn-2",
                role = MessageRole.USER,
                rawText = "still there?",
                attachmentPath = "u1/s1/img.jpg",
                createdAt = Instant.parse("2026-12-03T12:01:05Z"),
            ),
        )

        val reconciled = reconcileThreadMessages(
            currentMessages = listOf(pendingByTurnId, pendingByPayload, unpersistedPending),
            rows = rows,
            trackedTurnIds = mapOf("local-ctid-1" to "srv-turn-1"),
        )

        assertEquals(3, reconciled.size)
        assertEquals("local-ctid-1", reconciled[0].key)
        assertEquals("srv-msg-1", reconciled[0].serverId)
        assertFalse(reconciled[0].isPending)

        assertEquals("local-ctid-2", reconciled[1].key)
        assertEquals("srv-msg-2", reconciled[1].serverId)
        assertFalse(reconciled[1].isPending)

        assertEquals("local-ctid-3", reconciled[2].key)
        assertNull(reconciled[2].serverId)
        assertTrue(reconciled[2].isPending)
    }
}
