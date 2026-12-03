package com.meetup.ragclient.data

import com.meetup.ragclient.domain.model.ChatError
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Exception wrapper carrying a typed [ChatError] inside [Result] failures. */
class ChatErrorException(
    val chatError: ChatError,
    message: String = chatError.toDisplayMessage(),
    cause: Throwable? = null,
) : Exception(message, cause)

@Serializable
internal data class EdgeErrorBody(
    val error: String = "server_error",
    val detail: String? = null,
)

/** Converts a [ChatError] to a user-readable fallback message. */
fun ChatError.toDisplayMessage(): String = when (this) {
    ChatError.DailyLimitReached -> "Daily chat limit reached. Try again tomorrow."
    ChatError.NotAuthenticated -> "Please sign in to continue."
    ChatError.SessionNotFound -> "Conversation not found."
    ChatError.CharacterUnavailable -> "This character is currently unavailable."
    ChatError.EmptyMessage -> "Message cannot be empty."
    ChatError.MessageTooLong -> "Message is too long."
    ChatError.BadAttachment -> "Attachment could not be attached to this conversation."
    ChatError.ImageRefused -> "This image could not be accepted."
    ChatError.ReviewUnavailable -> "Image check is temporarily unavailable. Try again."
    ChatError.ImageTooLarge -> "Image exceeds the 6 MB or 4096 px limit."
    ChatError.UnsupportedImageType -> "Only JPEG, PNG, and WebP images are supported."
    ChatError.BadDimensions -> "Image dimensions are invalid."
    is ChatError.GenerationFailed -> detail?.takeIf { it.isNotBlank() } ?: "Reply failed. Tap to retry."
    is ChatError.NetworkError -> message?.takeIf { it.isNotBlank() } ?: "Network connection lost."
    is ChatError.ServerError -> detail?.takeIf { it.isNotBlank() } ?: "Server error ($statusCode: $code)."
}

internal fun mapHttpEdgeError(
    statusCode: Int,
    rawBody: String?,
    json: Json,
): ChatError {
    val parsed = rawBody
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { json.decodeFromString<EdgeErrorBody>(it) }.getOrNull() }
    val code = parsed?.error ?: "http_$statusCode"
    val detail = parsed?.detail

    return when (statusCode) {
        401 -> ChatError.NotAuthenticated
        400 -> when (code) {
            "empty_message" -> ChatError.EmptyMessage
            "message_too_long" -> ChatError.MessageTooLong
            "bad_dimensions" -> ChatError.BadDimensions
            else -> ChatError.ServerError(statusCode, code, detail)
        }
        403 -> when (code) {
            "bad_attachment" -> ChatError.BadAttachment
            else -> ChatError.ServerError(statusCode, code, detail)
        }
        404 -> when (code) {
            "session_not_found" -> ChatError.SessionNotFound
            "character_unavailable" -> ChatError.CharacterUnavailable
            else -> ChatError.ServerError(statusCode, code, detail)
        }
        413 -> ChatError.ImageTooLarge
        415 -> ChatError.UnsupportedImageType
        422 -> ChatError.ImageRefused
        429 -> when (code) {
            "daily_chat_limit_reached" -> ChatError.DailyLimitReached
            else -> ChatError.ServerError(statusCode, code, detail)
        }
        503 -> when (code) {
            "review_unavailable" -> ChatError.ReviewUnavailable
            else -> ChatError.ServerError(statusCode, code, detail)
        }
        else -> ChatError.ServerError(statusCode, code, detail)
    }
}

internal fun Throwable.toChatError(): ChatError = when (this) {
    is ChatErrorException -> chatError
    is java.io.IOException -> ChatError.NetworkError(message)
    else -> {
        val msg = message.orEmpty()
        when {
            msg.contains("daily_chat_limit", ignoreCase = true) -> ChatError.DailyLimitReached
            msg.contains("session_not_found", ignoreCase = true) -> ChatError.SessionNotFound
            msg.contains("not_authenticated", ignoreCase = true) -> ChatError.NotAuthenticated
            else -> ChatError.ServerError(500, "unexpected_error", msg.takeIf { it.isNotBlank() })
        }
    }
}
