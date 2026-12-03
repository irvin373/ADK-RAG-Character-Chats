package com.meetup.ragclient.domain.model

import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Kind of parsed message segment produced by the server or local parser. */
@Serializable
enum class SegmentType {
    @SerialName("dialogue")
    DIALOGUE,

    @SerialName("narration")
    NARRATION,
}

/** Single renderable segment inside a chat message. */
@Serializable
data class MessageSegment(
    val type: SegmentType,
    val text: String,
)

/** Author role of a chat message. */
@Serializable
enum class MessageRole {
    @SerialName("user")
    USER,

    @SerialName("assistant")
    ASSISTANT,
}

/**
 * Chat message with a stable client [key] separate from [serverId] (V2),
 * ensuring optimistic entries and confirmed rows share list item identity.
 */
@Serializable
data class ChatMessage(
    val key: String,
    val serverId: String? = null,
    val isPending: Boolean = false,
    val role: MessageRole,
    val segments: List<MessageSegment> = emptyList(),
    val rawText: String = "",
    val attachmentPath: String? = null,
    val attachmentWidth: Int? = null,
    val attachmentHeight: Int? = null,
    val noteQuote: String? = null,
    val createdAt: Instant,
)

/** Active or archived chat session metadata (`chat_session_view`). */
@Serializable
data class ChatSession(
    val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("character_id") val characterId: String,
    @SerialName("scenario_id") val scenarioId: String? = null,
    @SerialName("version_id") val versionId: String,
    val title: String? = null,
    val state: String = "active",
    val mood: String = "curious",
    @SerialName("mood_label") val moodLabel: String = "Feeling curious",
    @SerialName("mood_dot") val moodDot: String = "#34C759",
    @SerialName("last_read_at") val lastReadAt: Instant? = null,
    @SerialName("created_at") val createdAt: Instant? = null,
    @SerialName("updated_at") val updatedAt: Instant,
)

/** Conversation list entry returned by `recent_conversations()`. */
@Serializable
data class ConversationSummary(
    @SerialName("session_id") val sessionId: String,
    @SerialName("character_id") val characterId: String,
    @SerialName("character_slug") val characterSlug: String,
    @SerialName("character_name") val characterName: String,
    @SerialName("portrait_asset") val portraitAsset: String? = null,
    @SerialName("story_title") val storyTitle: String? = null,
    @SerialName("last_message") val lastMessage: String,
    @SerialName("last_message_at") val lastMessageAt: Instant,
    @SerialName("unread_count") val unreadCount: Int = 0,
)

/** Uploaded attachment descriptor returned by `POST /functions/v1/chat-image`. */
@Serializable
data class UploadedImage(
    val path: String,
    val width: Int,
    val height: Int,
)
