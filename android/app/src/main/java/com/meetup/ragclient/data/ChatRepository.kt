package com.meetup.ragclient.data

import com.meetup.ragclient.domain.logic.ChatSseEvent
import com.meetup.ragclient.domain.logic.RecentConversationsState
import com.meetup.ragclient.domain.logic.applyFetchedConversations
import com.meetup.ragclient.domain.logic.extractMood
import com.meetup.ragclient.domain.logic.markConversationsDirtyOnCompletedTurn
import com.meetup.ragclient.domain.logic.noteQuoteOrNull
import com.meetup.ragclient.domain.logic.parseSegments
import com.meetup.ragclient.domain.logic.removeConversationOnDelete
import com.meetup.ragclient.domain.logic.shouldRefreshConversations
import com.meetup.ragclient.domain.logic.withCompletedTurn
import com.meetup.ragclient.domain.logic.zeroUnreadOnSessionRead
import com.meetup.ragclient.domain.model.ChatCharacter
import com.meetup.ragclient.domain.model.ChatConfig
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.ChatMessage
import com.meetup.ragclient.domain.model.ChatMood
import com.meetup.ragclient.domain.model.ChatScenario
import com.meetup.ragclient.domain.model.ChatSession
import com.meetup.ragclient.domain.model.ConversationSummary
import com.meetup.ragclient.domain.model.FailedTurn
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import com.meetup.ragclient.domain.model.ThreadCacheState
import com.meetup.ragclient.domain.model.UploadedImage
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Core chat catalog, session, thread cache, and turn-streaming repository. */
interface ChatRepository {
    val conversationsState: StateFlow<RecentConversationsState>

    fun observeThread(sessionId: String): StateFlow<ThreadCacheState>

    suspend fun fetchCharacters(): Result<List<ChatCharacter>>
    suspend fun fetchScenarios(characterId: String): Result<List<ChatScenario>>
    suspend fun fetchMoods(): Result<List<ChatMood>>
    suspend fun fetchConfig(): Result<ChatConfig>

    suspend fun startSession(characterId: String, scenarioId: String? = null): Result<String>
    suspend fun loadThread(sessionId: String, forceRefresh: Boolean = false): Result<Unit>
    suspend fun markRead(sessionId: String): Result<Unit>
    suspend fun refreshConversations(): Result<List<ConversationSummary>>
    suspend fun refreshConversationsIfDirty(): Result<List<ConversationSummary>>
    suspend fun deleteSession(sessionId: String): Result<Unit>

    suspend fun sendTurn(
        sessionId: String,
        message: String,
        opening: Boolean = false,
        noteQuote: String? = null,
        attachment: UploadedImage? = null,
    ): Result<Unit>

    suspend fun retryTurn(sessionId: String): Result<Unit>
    suspend fun reportMessage(sessionId: String, messageId: String, reason: String): Result<Unit>
}

@Serializable
internal data class ChatMessageRowDto(
    val id: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("turn_id") val turnId: String? = null,
    val role: MessageRole,
    @SerialName("segments_json") val segmentsJson: List<MessageSegment> = emptyList(),
    @SerialName("raw_text") val rawText: String = "",
    @SerialName("attachment_path") val attachmentPath: String? = null,
    @SerialName("attachment_width") val attachmentWidth: Int? = null,
    @SerialName("attachment_height") val attachmentHeight: Int? = null,
    @SerialName("note_quote") val noteQuote: String? = null,
    @SerialName("created_at") val createdAt: Instant,
)

@Serializable
private data class SessionReadMeta(
    @SerialName("last_read_at") val lastReadAt: Instant? = null,
)

@Serializable
private data class StartSessionParams(
    @SerialName("p_character_id") val characterId: String,
    @SerialName("p_scenario_id") val scenarioId: String? = null,
)

@Serializable
private data class SessionIdParam(
    @SerialName("p_session_id") val sessionId: String,
)

@Serializable
private data class MessageReportInsert(
    @SerialName("reporter_id") val reporterId: String,
    @SerialName("session_id") val sessionId: String,
    @SerialName("message_id") val messageId: String,
    val reason: String,
)

private fun ChatMessageRowDto.toDomain(preservedKey: String? = null): ChatMessage {
    val resolvedSegments = when {
        segmentsJson.isNotEmpty() -> segmentsJson
        rawText.isBlank() -> emptyList()
        role == MessageRole.USER -> listOf(MessageSegment(SegmentType.DIALOGUE, rawText.trim()))
        else -> parseSegments(extractMood(rawText).text)
    }
    return ChatMessage(
        key = preservedKey ?: id,
        serverId = id,
        isPending = false,
        role = role,
        segments = resolvedSegments,
        rawText = rawText,
        attachmentPath = attachmentPath,
        attachmentWidth = attachmentWidth,
        attachmentHeight = attachmentHeight,
        noteQuote = noteQuote,
        createdAt = createdAt,
    )
}

/** Strips any incomplete trailing `[mood:...` prefix while streaming deltas so raw tags never flash. */
internal fun stripPartialMoodTag(raw: String): String {
    val completeStripped = extractMood(raw).text
    val partialIdx = completeStripped.lastIndexOf("[mood:")
    return if (partialIdx >= 0 && !completeStripped.substring(partialIdx).contains(']')) {
        completeStripped.substring(0, partialIdx).trimEnd()
    } else {
        completeStripped
    }
}

/**
 * Reconciles fetched DB [rows] with [currentMessages] while preserving stable client keys (V2):
 * 1. Matches existing confirmed messages by [ChatMessage.serverId].
 * 2. Matches unlinked local user messages against DB rows by tracked server [ChatMessageRowDto.turnId]
 *    or, if `turn_started` was not yet observed, by matching user payload within a 30s clock skew window.
 * 3. Keeps any remaining pending local bubbles not yet persisted in [rows].
 */
internal fun reconcileThreadMessages(
    currentMessages: List<ChatMessage>,
    rows: List<ChatMessageRowDto>,
    trackedTurnIds: Map<String, String> = emptyMap(),
): List<ChatMessage> {
    val existingKeyByServerId = currentMessages
        .mapNotNull { msg -> msg.serverId?.let { id -> id to msg.key } }
        .toMap()

    val preservedKeyByRowId = mutableMapOf<String, String>()
    val claimedRowIds = mutableSetOf<String>()
    val matchedLocalKeys = mutableSetOf<String>()

    for (dto in rows) {
        val existingKey = existingKeyByServerId[dto.id] ?: continue
        preservedKeyByRowId[dto.id] = existingKey
        claimedRowIds.add(dto.id)
        matchedLocalKeys.add(existingKey)
    }

    val unlinkedLocalUsers = currentMessages.filter { msg ->
        msg.serverId == null && msg.role == MessageRole.USER && msg.key !in matchedLocalKeys
    }

    for (local in unlinkedLocalUsers) {
        val trackedTurnId = trackedTurnIds[local.key] ?: continue
        val matchedRow = rows.firstOrNull { dto ->
            dto.id !in claimedRowIds &&
                dto.role == MessageRole.USER &&
                dto.turnId == trackedTurnId
        } ?: continue
        preservedKeyByRowId[matchedRow.id] = local.key
        claimedRowIds.add(matchedRow.id)
        matchedLocalKeys.add(local.key)
    }

    for (local in unlinkedLocalUsers) {
        if (local.key in matchedLocalKeys) continue
        val trackedTurnId = trackedTurnIds[local.key]
        val matchedRow = rows.firstOrNull { dto ->
            dto.id !in claimedRowIds &&
                dto.role == MessageRole.USER &&
                (trackedTurnId == null || dto.turnId == null || dto.turnId == trackedTurnId) &&
                dto.rawText == local.rawText &&
                dto.noteQuote == local.noteQuote &&
                dto.attachmentPath == local.attachmentPath &&
                dto.createdAt >= local.createdAt - 30.seconds
        } ?: continue
        preservedKeyByRowId[matchedRow.id] = local.key
        claimedRowIds.add(matchedRow.id)
        matchedLocalKeys.add(local.key)
    }

    val loaded = rows.map { dto ->
        dto.toDomain(preservedKey = preservedKeyByRowId[dto.id])
    }

    val pendingLocals = currentMessages.filter { pending ->
        pending.isPending &&
            pending.key !in matchedLocalKeys &&
            (pending.serverId == null || loaded.none { it.serverId == pending.serverId })
    }

    return loaded + pendingLocals
}

class SupabaseChatRepository(
    private val supabase: SupabaseClient,
    private val authRepository: AuthRepository,
    private val sseChatClient: SseChatClient,
) : ChatRepository {

    private val _conversationsState = MutableStateFlow(RecentConversationsState())
    override val conversationsState: StateFlow<RecentConversationsState> =
        _conversationsState.asStateFlow()

    private val threadFlows = ConcurrentHashMap<String, MutableStateFlow<ThreadCacheState>>()
    private val sessionTurnIds = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    private fun threadFlow(sessionId: String): MutableStateFlow<ThreadCacheState> =
        threadFlows.computeIfAbsent(sessionId) {
            MutableStateFlow(ThreadCacheState(sessionId = sessionId))
        }

    override fun observeThread(sessionId: String): StateFlow<ThreadCacheState> =
        threadFlow(sessionId).asStateFlow()

    override suspend fun fetchCharacters(): Result<List<ChatCharacter>> = runCatching {
        supabase.postgrest.from("characters")
            .select {
                filter { eq("active", true) }
                order("display_name", Order.ASCENDING)
            }
            .decodeList<ChatCharacter>()
    }

    override suspend fun fetchScenarios(characterId: String): Result<List<ChatScenario>> = runCatching {
        supabase.postgrest.from("chat_scenarios")
            .select {
                filter {
                    eq("character_id", characterId)
                    eq("active", true)
                }
                order("story_time_order", Order.ASCENDING)
            }
            .decodeList<ChatScenario>()
    }

    override suspend fun fetchMoods(): Result<List<ChatMood>> = runCatching {
        supabase.postgrest.from("chat_moods")
            .select {
                order("sort_order", Order.ASCENDING)
            }
            .decodeList<ChatMood>()
    }

    override suspend fun fetchConfig(): Result<ChatConfig> = runCatching {
        supabase.postgrest.from("chat_config")
            .select { limit(1) }
            .decodeSingleOrNull<ChatConfig>() ?: ChatConfig()
    }

    override suspend fun startSession(
        characterId: String,
        scenarioId: String?,
    ): Result<String> = runCatching {
        supabase.postgrest.rpc(
            function = "start_chat_session",
            parameters = StartSessionParams(characterId = characterId, scenarioId = scenarioId),
        ).decodeAs<String>()
    }

    override suspend fun loadThread(
        sessionId: String,
        forceRefresh: Boolean,
    ): Result<Unit> = runCatching {
        val stateFlow = threadFlow(sessionId)
        val snapshot = stateFlow.value
        // V4: background/resume refresh must never run mid-turn.
        if (snapshot.isStreaming) {
            return@runCatching
        }

        // V3: mark refreshing while fetch is in flight so opening/note-reply is gated.
        stateFlow.update { it.copy(isRefreshing = true, error = null) }

        try {
            val session = supabase.postgrest.from("chat_session_view")
                .select {
                    filter { eq("id", sessionId) }
                    limit(1)
                }
                .decodeSingleOrNull<ChatSession>()

            val readMeta = supabase.postgrest.from("chat_sessions")
                .select(Columns.list("last_read_at")) {
                    filter { eq("id", sessionId) }
                    limit(1)
                }
                .decodeSingleOrNull<SessionReadMeta>()

            val rows = supabase.postgrest.from("chat_messages")
                .select {
                    filter { eq("session_id", sessionId) }
                    order("created_at", Order.ASCENDING)
                }
                .decodeList<ChatMessageRowDto>()

            val trackedTurnIds = sessionTurnIds[sessionId]?.toMap().orEmpty()
            stateFlow.update { current ->
                // Re-check V4 if streaming started while network fetch was in flight.
                if (current.isStreaming) {
                    return@update current.copy(isRefreshing = false)
                }
                val mergedSession = (session ?: current.session)?.let { base ->
                    base.copy(lastReadAt = readMeta?.lastReadAt ?: current.session?.lastReadAt)
                }
                current.copy(
                    session = mergedSession,
                    messages = reconcileThreadMessages(
                        currentMessages = current.messages,
                        rows = rows,
                        trackedTurnIds = trackedTurnIds,
                    ),
                    isLoaded = true,
                    isRefreshing = false,
                    currentMood = mergedSession?.mood ?: current.currentMood,
                )
            }
            val linkedKeys = stateFlow.value.messages
                .filter { it.serverId != null }
                .mapTo(mutableSetOf()) { it.key }
            sessionTurnIds[sessionId]?.keys?.removeAll(linkedKeys)
        } catch (e: Throwable) {
            stateFlow.update { it.copy(isRefreshing = false, error = e.toChatError()) }
            throw e
        }
    }

    override suspend fun markRead(sessionId: String): Result<Unit> = runCatching {
        val readAt = supabase.postgrest.rpc(
            function = "mark_session_read",
            parameters = SessionIdParam(sessionId),
        ).decodeAs<Instant>()

        threadFlow(sessionId).update { state ->
            state.copy(session = state.session?.copy(lastReadAt = readAt))
        }
        _conversationsState.update { state ->
            zeroUnreadOnSessionRead(state, sessionId)
        }
    }

    override suspend fun refreshConversations(): Result<List<ConversationSummary>> = runCatching {
        _conversationsState.update { it.copy(isLoading = true) }
        try {
            val fetched = supabase.postgrest.rpc("recent_conversations")
                .decodeList<ConversationSummary>()
            _conversationsState.update { state ->
                applyFetchedConversations(state, fetched)
            }
            _conversationsState.value.conversations
        } catch (e: Throwable) {
            _conversationsState.update { it.copy(isLoading = false) }
            throw e
        }
    }

    override suspend fun refreshConversationsIfDirty(): Result<List<ConversationSummary>> =
        if (shouldRefreshConversations(_conversationsState.value)) {
            refreshConversations()
        } else {
            Result.success(_conversationsState.value.conversations)
        }

    override suspend fun deleteSession(sessionId: String): Result<Unit> = runCatching {
        supabase.postgrest.rpc(
            function = "delete_chat_session",
            parameters = SessionIdParam(sessionId),
        )
        _conversationsState.update { state ->
            removeConversationOnDelete(state, sessionId)
        }
        threadFlows.remove(sessionId)
        sessionTurnIds.remove(sessionId)
        Unit
    }

    override suspend fun sendTurn(
        sessionId: String,
        message: String,
        opening: Boolean,
        noteQuote: String?,
        attachment: UploadedImage?,
    ): Result<Unit> {
        val stateFlow = threadFlow(sessionId)
        val current = stateFlow.value

        // V3: opening or note-reply turns must wait until thread has loaded and no refresh is in flight.
        if ((opening || !noteQuote.isNullOrBlank()) && !current.canAutoSend) {
            return Result.failure(
                IllegalStateException("Thread is not ready yet (loaded=${current.isLoaded}, refreshing=${current.isRefreshing})"),
            )
        }

        val trimmedMessage = message.trim()
        val cleanQuote = noteQuoteOrNull(noteQuote)
        if (!opening && trimmedMessage.isEmpty() && attachment == null) {
            return Result.failure(ChatErrorException(ChatError.EmptyMessage))
        }

        val clientTurnId = UUID.randomUUID().toString()
        val optimisticUser = if (opening) {
            null
        } else {
            ChatMessage(
                key = "local-$clientTurnId",
                serverId = null,
                isPending = true,
                role = MessageRole.USER,
                segments = if (trimmedMessage.isNotEmpty()) {
                    listOf(MessageSegment(SegmentType.DIALOGUE, trimmedMessage))
                } else {
                    emptyList()
                },
                rawText = trimmedMessage,
                attachmentPath = attachment?.path,
                attachmentWidth = attachment?.width,
                attachmentHeight = attachment?.height,
                noteQuote = cleanQuote,
                createdAt = Clock.System.now(),
            )
        }

        if (optimisticUser != null) {
            stateFlow.update { state ->
                state.copy(messages = state.messages + optimisticUser)
            }
        }

        return executeTurn(
            sessionId = sessionId,
            clientTurnId = clientTurnId,
            optimisticUser = optimisticUser,
            message = trimmedMessage,
            opening = opening,
            noteQuote = cleanQuote,
            attachment = attachment,
        )
    }

    override suspend fun retryTurn(sessionId: String): Result<Unit> {
        val stateFlow = threadFlow(sessionId)
        val failed = stateFlow.value.failedTurn
            ?: return Result.failure(IllegalStateException("No failed turn to retry"))

        val existingUser = failed.optimisticUserKey?.let { key ->
            stateFlow.value.messages.firstOrNull { it.key == key }
        }
        val optimisticUser = when {
            failed.opening -> null
            existingUser != null -> existingUser
            else -> ChatMessage(
                key = failed.optimisticUserKey ?: "local-${failed.clientTurnId}",
                serverId = null,
                isPending = true,
                role = MessageRole.USER,
                segments = if (failed.message.isNotEmpty()) {
                    listOf(MessageSegment(SegmentType.DIALOGUE, failed.message))
                } else {
                    emptyList()
                },
                rawText = failed.message,
                attachmentPath = failed.attachment?.path,
                attachmentWidth = failed.attachment?.width,
                attachmentHeight = failed.attachment?.height,
                noteQuote = failed.noteQuote,
                createdAt = Clock.System.now(),
            ).also { recreated ->
                stateFlow.update { it.copy(messages = it.messages + recreated) }
            }
        }

        return executeTurn(
            sessionId = sessionId,
            clientTurnId = failed.clientTurnId,
            optimisticUser = optimisticUser,
            message = failed.message,
            opening = failed.opening,
            noteQuote = failed.noteQuote,
            attachment = failed.attachment,
        )
    }

    private suspend fun executeTurn(
        sessionId: String,
        clientTurnId: String,
        optimisticUser: ChatMessage?,
        message: String,
        opening: Boolean,
        noteQuote: String?,
        attachment: UploadedImage?,
    ): Result<Unit> = runCatching {
        val token = authRepository.currentAccessToken()
            ?: throw ChatErrorException(ChatError.NotAuthenticated)

        val stateFlow = threadFlow(sessionId)
        stateFlow.update {
            it.copy(
                isStreaming = true,
                streamingRawText = "",
                streamingSegments = emptyList(),
                failedTurn = null,
                error = null,
            )
        }

        val request = ChatTurnRequest(
            sessionId = sessionId,
            message = message,
            clientTurnId = clientTurnId,
            opening = opening,
            noteQuote = noteQuote.orEmpty(),
            attachmentPath = attachment?.path,
            attachmentWidth = attachment?.width,
            attachmentHeight = attachment?.height,
        )

        var rawAccumulated = ""
        var terminalFailure: ChatError? = null

        sseChatClient.streamTurn(token, request).collect { item ->
            when (item) {
                is SseStreamItem.Failure -> {
                    terminalFailure = item.error
                }
                is SseStreamItem.Event -> when (val event = item.event) {
                    is ChatSseEvent.TurnStarted -> {
                        if (optimisticUser != null) {
                            sessionTurnIds
                                .computeIfAbsent(sessionId) { ConcurrentHashMap() }[optimisticUser.key] = event.turnId
                        }
                    }
                    is ChatSseEvent.SegmentDelta -> {
                        rawAccumulated += event.text
                        val cleanedPreview = stripPartialMoodTag(rawAccumulated)
                        val previewSegments = parseSegments(cleanedPreview)
                        stateFlow.update { state ->
                            state.copy(
                                streamingRawText = cleanedPreview,
                                streamingSegments = previewSegments,
                            )
                        }
                    }
                    is ChatSseEvent.Mood -> {
                        stateFlow.update { state ->
                            state.copy(
                                currentMood = event.mood,
                                session = state.session?.copy(mood = event.mood),
                            )
                        }
                    }
                    is ChatSseEvent.TurnCompleted -> {
                        val completedAt = Clock.System.now()
                        val cleaned = extractMood(rawAccumulated).text
                        stateFlow.update { state ->
                            val mergedMessages = withCompletedTurn(
                                messages = state.messages,
                                optimisticUserMessage = optimisticUser,
                                assistantMessageId = event.messageId,
                                assistantSegments = event.segments,
                                assistantRawText = cleaned,
                                completedAt = completedAt,
                            )
                            state.copy(
                                messages = mergedMessages,
                                isStreaming = false,
                                streamingRawText = "",
                                streamingSegments = emptyList(),
                                failedTurn = null,
                                error = null,
                            )
                        }
                        val previewText = cleaned.ifBlank {
                            event.segments.joinToString(" ") { it.text }
                        }
                        _conversationsState.update { convState ->
                            markConversationsDirtyOnCompletedTurn(
                                state = convState,
                                sessionId = sessionId,
                                lastMessage = previewText,
                                completedAt = completedAt,
                            )
                        }
                    }
                    is ChatSseEvent.TurnError -> {
                        terminalFailure = ChatError.GenerationFailed(event.detail ?: event.error)
                    }
                }
            }
        }

        val failure = terminalFailure
        if (failure != null) {
            stateFlow.update { state ->
                state.copy(
                    isStreaming = false,
                    streamingRawText = "",
                    streamingSegments = emptyList(),
                    error = failure,
                    failedTurn = FailedTurn(
                        clientTurnId = clientTurnId,
                        optimisticUserKey = optimisticUser?.key,
                        message = message,
                        opening = opening,
                        noteQuote = noteQuote,
                        attachment = attachment,
                        error = failure,
                    ),
                )
            }
            throw ChatErrorException(failure)
        }
    }

    override suspend fun reportMessage(
        sessionId: String,
        messageId: String,
        reason: String,
    ): Result<Unit> = runCatching {
        val reporterId = authRepository.currentUserId()
            ?: throw ChatErrorException(ChatError.NotAuthenticated)
        val trimmed = reason.trim()
        require(trimmed.length in 1..500) { "Report reason must be 1..500 characters" }

        // CRITICAL R4: authenticated users have INSERT-only grant and ZERO SELECT policy on
        // message_reports. Do NOT request RETURNING / .select() (default Prefer: return=minimal).
        supabase.postgrest.from("message_reports").insert(
            MessageReportInsert(
                reporterId = reporterId,
                sessionId = sessionId,
                messageId = messageId,
                reason = trimmed,
            ),
        )
        Unit
    }
}
