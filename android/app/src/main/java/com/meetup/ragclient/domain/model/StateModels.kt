package com.meetup.ragclient.domain.model

import kotlinx.serialization.Serializable

/** Signed-in Google user metadata derived from Supabase Auth (C7). */
@Serializable
data class UserProfile(
    val id: String,
    val displayName: String? = null,
    val email: String? = null,
    val avatarUrl: String? = null,
)

/** Top-level authentication state observed by navigation and UI. */
sealed interface AuthState {
    data object Loading : AuthState
    data object Unauthenticated : AuthState
    data class Authenticated(val user: UserProfile) : AuthState
}

/** Typed domain errors mapped from edge functions, RPCs, and network failures. */
sealed interface ChatError {
    data object DailyLimitReached : ChatError
    data object NotAuthenticated : ChatError
    data object SessionNotFound : ChatError
    data object CharacterUnavailable : ChatError
    data object EmptyMessage : ChatError
    data object MessageTooLong : ChatError
    data object BadAttachment : ChatError
    data object ImageRefused : ChatError
    data object ReviewUnavailable : ChatError
    data object ImageTooLarge : ChatError
    data object UnsupportedImageType : ChatError
    data object BadDimensions : ChatError
    data class GenerationFailed(val detail: String? = null) : ChatError
    data class NetworkError(val message: String? = null) : ChatError
    data class ServerError(
        val statusCode: Int,
        val code: String,
        val detail: String? = null,
    ) : ChatError
}

/** Preserved turn payload for idempotent retry after a dropped stream or failure (V1, AC9). */
data class FailedTurn(
    val clientTurnId: String,
    val optimisticUserKey: String?,
    val message: String,
    val opening: Boolean = false,
    val noteQuote: String? = null,
    val attachment: UploadedImage? = null,
    val error: ChatError,
)

/**
 * Per-session cached state held in [com.meetup.ragclient.data.ChatRepository].
 * Enforces V3 (gate opening/note reply on [canAutoSend]) and V4 (skip background refresh mid-turn).
 */
data class ThreadCacheState(
    val sessionId: String,
    val session: ChatSession? = null,
    val messages: List<ChatMessage> = emptyList(),
    val isLoaded: Boolean = false,
    val isRefreshing: Boolean = false,
    val isStreaming: Boolean = false,
    val streamingRawText: String = "",
    val streamingSegments: List<MessageSegment> = emptyList(),
    val currentMood: String? = null,
    val failedTurn: FailedTurn? = null,
    val error: ChatError? = null,
) {
    /** V3: only allow automatic opening or note reply after initial fetch settles. */
    val canAutoSend: Boolean
        get() = isLoaded && !isRefreshing
}
