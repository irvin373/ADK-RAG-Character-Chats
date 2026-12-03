package com.meetup.ragclient.ui.chat

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meetup.ragclient.data.ChatErrorException
import com.meetup.ragclient.data.ChatImageRepository
import com.meetup.ragclient.data.ChatRepository
import com.meetup.ragclient.data.ThemePreferencesRepository
import com.meetup.ragclient.data.toDisplayMessage
import com.meetup.ragclient.domain.logic.ChatRow
import com.meetup.ragclient.domain.logic.buildChatRows
import com.meetup.ragclient.domain.logic.noteQuoteOrNull
import com.meetup.ragclient.domain.model.ChatCharacter
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.ChatMessage
import com.meetup.ragclient.domain.model.ChatMood
import com.meetup.ragclient.domain.model.ChatSession
import com.meetup.ragclient.domain.model.FailedTurn
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.ThreadCacheState
import com.meetup.ragclient.domain.model.UploadedImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone

/** Immutable UI state rendered by [ChatScreen]. */
data class ChatUiState(
    val sessionId: String? = null,
    val session: ChatSession? = null,
    val character: ChatCharacter? = null,
    val moodSlug: String = "curious",
    val moodLabel: String = "Feeling curious",
    val moodDotColorHex: String = "#34C759",
    val rows: List<ChatRow> = emptyList(),
    val streamingSegments: List<MessageSegment> = emptyList(),
    val streamingRawText: String = "",
    val isStreaming: Boolean = false,
    val isLoaded: Boolean = false,
    val isRefreshing: Boolean = false,
    val canAutoSend: Boolean = false,
    val isInitializingSession: Boolean = false,
    val inputText: String = "",
    val maxInputChars: Int = DEFAULT_MAX_INPUT_CHARS,
    val pendingNoteQuote: String? = null,
    val pendingImage: UploadedImage? = null,
    val pendingImageUri: Uri? = null,
    val isUploadingImage: Boolean = false,
    val errorBanner: String? = null,
    val errorKind: ChatError? = null,
    val failedTurn: FailedTurn? = null,
    val reportTargetMessage: ChatMessage? = null,
    val isReporting: Boolean = false,
    val signedImageUrls: Map<String, String> = emptyMap(),
    val failedImagePaths: Set<String> = emptySet(),
    val isDarkTheme: Boolean = true,
) {
    companion object {
        const val DEFAULT_MAX_INPUT_CHARS = 2000
    }
}

private data class LocalComposerState(
    val sessionId: String? = null,
    val isInitializingSession: Boolean = false,
    val initialRefreshSettled: Boolean = false,
    val inputText: String = "",
    val maxInputChars: Int = ChatUiState.DEFAULT_MAX_INPUT_CHARS,
    val pendingNoteQuote: String? = null,
    val pendingImage: UploadedImage? = null,
    val pendingImageUri: Uri? = null,
    val isUploadingImage: Boolean = false,
    val localErrorMessage: String? = null,
    val localErrorKind: ChatError? = null,
    val errorDismissed: Boolean = false,
    val reportTargetMessage: ChatMessage? = null,
    val isReporting: Boolean = false,
    val signedImageUrls: Map<String, String> = emptyMap(),
    val failedImagePaths: Set<String> = emptySet(),
)

private val DEFAULT_MOODS_BY_SLUG: Map<String, ChatMood> = listOf(
    ChatMood("curious", "Feeling curious", "#34C759", 10),
    ChatMood("playful", "Feeling playful", "#34C759", 20),
    ChatMood("guarded", "Feeling guarded", "#FFB020", 30),
    ChatMood("warm", "Feeling warm", "#34C759", 40),
    ChatMood("restless", "Feeling restless", "#FFB020", 50),
    ChatMood("wounded", "Feeling wounded", "#FF6B6B", 60),
    ChatMood("cold", "Feeling cold", "#8E8E93", 70),
    ChatMood("amused", "Feeling amused", "#34C759", 80),
    ChatMood("conflicted", "Feeling conflicted", "#FFB020", 90),
).associateBy { it.slug }

private data class MetadataState(
    val character: ChatCharacter? = null,
    val moodsBySlug: Map<String, ChatMood> = DEFAULT_MOODS_BY_SLUG,
)

/** ViewModel for a single character chat thread enforcing V1-V4, AC8-AC10, and AC12b. */
class ChatViewModel(
    private val chatRepository: ChatRepository,
    private val chatImageRepository: ChatImageRepository,
    private val themePreferencesRepository: ThemePreferencesRepository,
    val characterId: String,
    initialSessionId: String? = null,
    initialNoteQuote: String? = null,
    private val clock: Clock = Clock.System,
    private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
) : ViewModel() {

    private val localState = MutableStateFlow(
        LocalComposerState(
            sessionId = initialSessionId?.takeIf { it.isNotBlank() },
            pendingNoteQuote = noteQuoteOrNull(initialNoteQuote),
        ),
    )
    private val metadataState = MutableStateFlow(MetadataState())
    private val threadState = MutableStateFlow<ThreadCacheState?>(null)
    private val isDarkThemeState = MutableStateFlow(true)

    private val _uiState = MutableStateFlow(
        ChatUiState(
            sessionId = localState.value.sessionId,
            pendingNoteQuote = localState.value.pendingNoteQuote,
        ),
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _snackbarMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val snackbarMessages: SharedFlow<String> = _snackbarMessages.asSharedFlow()

    private var threadObserveJob: Job? = null
    private var initialLoadInFlight = false
    private var autoOpeningTriggered = false
    private var previousStreaming = false
    private var lastObservedThreadError: ChatError? = null
    private val inFlightImagePaths = mutableSetOf<String>()

    private val stateLock = Any()

    init {
        publishUiState()
        observeThemePreference()
        loadMetadata()
        initializeSession(existingSessionId = initialSessionId?.takeIf { it.isNotBlank() })
    }

    private fun publishUiState() {
        val combined = synchronized(stateLock) {
            val local = localState.value
            val thread = threadState.value
            val metadata = metadataState.value
            val isDark = isDarkThemeState.value

            val messages = thread?.messages.orEmpty()
            val session = thread?.session
            val moodSlug = thread?.currentMood
                ?: session?.mood
                ?: "curious"
            val moodMeta = metadata.moodsBySlug[moodSlug]
            val moodLabel = moodMeta?.label
                ?: session?.takeIf { it.mood == moodSlug }?.moodLabel
                ?: "Feeling $moodSlug"
            val moodDot = moodMeta?.dotColor
                ?: session?.takeIf { it.mood == moodSlug }?.moodDot
                ?: "#34C759"

            val canAutoSend = local.initialRefreshSettled && (thread?.canAutoSend == true)

            val threadError = thread?.failedTurn?.error ?: thread?.error
            val resolvedErrorKind = local.localErrorKind ?: threadError
            val resolvedErrorBanner = when {
                local.errorDismissed -> null
                local.localErrorMessage != null -> local.localErrorMessage
                threadError != null -> threadError.toDisplayMessage()
                else -> null
            }

            val rows = buildChatRows(
                messages = messages,
                lastReadAt = session?.lastReadAt,
                now = clock.now(),
                timeZone = timeZone,
            )

            ChatUiState(
                sessionId = local.sessionId,
                session = session,
                character = metadata.character,
                moodSlug = moodSlug,
                moodLabel = moodLabel,
                moodDotColorHex = moodDot,
                rows = rows,
                streamingSegments = thread?.streamingSegments.orEmpty(),
                streamingRawText = thread?.streamingRawText.orEmpty(),
                isStreaming = thread?.isStreaming == true,
                isLoaded = thread?.isLoaded == true,
                isRefreshing = thread?.isRefreshing == true,
                canAutoSend = canAutoSend,
                isInitializingSession = local.isInitializingSession,
                inputText = local.inputText,
                maxInputChars = local.maxInputChars,
                pendingNoteQuote = local.pendingNoteQuote,
                pendingImage = local.pendingImage,
                pendingImageUri = local.pendingImageUri,
                isUploadingImage = local.isUploadingImage,
                errorBanner = resolvedErrorBanner,
                errorKind = resolvedErrorKind,
                failedTurn = thread?.failedTurn,
                reportTargetMessage = local.reportTargetMessage,
                isReporting = local.isReporting,
                signedImageUrls = local.signedImageUrls,
                failedImagePaths = local.failedImagePaths,
                isDarkTheme = isDark,
            )
        }
        _uiState.value = combined
        maybeAutoSendOpening(combined)
    }

    private fun updateLocalState(transform: (LocalComposerState) -> LocalComposerState) {
        synchronized(stateLock) {
            localState.update(transform)
        }
        publishUiState()
    }

    private fun observeThemePreference() {
        viewModelScope.launch {
            themePreferencesRepository.isDarkChatTheme.collect { isDark ->
                synchronized(stateLock) {
                    isDarkThemeState.value = isDark
                }
                publishUiState()
            }
        }
    }

    private fun loadMetadata() {
        viewModelScope.launch {
            chatRepository.fetchCharacters().onSuccess { characters ->
                val match = characters.firstOrNull { it.id == characterId }
                if (match != null) {
                    synchronized(stateLock) {
                        metadataState.update { it.copy(character = match) }
                    }
                    publishUiState()
                }
            }
        }
        viewModelScope.launch {
            chatRepository.fetchMoods().onSuccess { moods ->
                if (moods.isNotEmpty()) {
                    val merged = DEFAULT_MOODS_BY_SLUG + moods.associateBy { it.slug }
                    synchronized(stateLock) {
                        metadataState.update { it.copy(moodsBySlug = merged) }
                    }
                    publishUiState()
                }
            }
        }
        viewModelScope.launch {
            chatRepository.fetchConfig().onSuccess { config ->
                updateLocalState { state ->
                    val maxChars = config.maxInputChars.coerceAtLeast(1)
                    state.copy(
                        maxInputChars = maxChars,
                        inputText = state.inputText.take(maxChars),
                    )
                }
            }
        }
    }

    private fun initializeSession(existingSessionId: String?) {
        if (existingSessionId != null) {
            attachAndLoadSession(existingSessionId)
            return
        }

        viewModelScope.launch {
            updateLocalState {
                it.copy(
                    isInitializingSession = true,
                    localErrorMessage = null,
                    localErrorKind = null,
                    errorDismissed = false,
                )
            }
            chatRepository.startSession(characterId = characterId)
                .onSuccess { newSessionId ->
                    updateLocalState {
                        it.copy(
                            sessionId = newSessionId,
                            isInitializingSession = false,
                        )
                    }
                    attachAndLoadSession(newSessionId)
                }
                .onFailure { error ->
                    updateLocalState {
                        it.copy(
                            isInitializingSession = false,
                            localErrorMessage = error.toUserMessage(),
                            localErrorKind = (error as? ChatErrorException)?.chatError,
                            errorDismissed = false,
                        )
                    }
                }
        }
    }

    private fun attachAndLoadSession(sessionId: String) {
        threadObserveJob?.cancel()
        val observedFlow = chatRepository.observeThread(sessionId)
        threadObserveJob = viewModelScope.launch {
            observedFlow.collect { snapshot ->
                val currentError = snapshot.failedTurn?.error ?: snapshot.error
                synchronized(stateLock) {
                    if (currentError != null && currentError != lastObservedThreadError) {
                        localState.update { it.copy(errorDismissed = false) }
                    }
                    lastObservedThreadError = currentError
                    threadState.value = snapshot
                }

                val wasStreaming = previousStreaming
                previousStreaming = snapshot.isStreaming
                publishUiState()

                if (wasStreaming && !snapshot.isStreaming && snapshot.failedTurn == null) {
                    launch {
                        chatRepository.markRead(sessionId)
                    }
                }
            }
        }

        viewModelScope.launch {
            initialLoadInFlight = true
            try {
                // V4: force refresh on initial open.
                val result = chatRepository.loadThread(sessionId, forceRefresh = true)
                updateLocalState { it.copy(initialRefreshSettled = true) }
                if (result.isSuccess) {
                    chatRepository.markRead(sessionId)
                } else {
                    result.exceptionOrNull()?.let { err ->
                        updateLocalState {
                            it.copy(
                                localErrorMessage = err.toUserMessage(),
                                localErrorKind = (err as? ChatErrorException)?.chatError,
                                errorDismissed = false,
                            )
                        }
                    }
                }
            } finally {
                initialLoadInFlight = false
            }
        }
    }

    /** V3: only trigger automatic opening after thread has loaded and no refresh is active. */
    private fun maybeAutoSendOpening(state: ChatUiState) {
        val sid = state.sessionId ?: return
        if (autoOpeningTriggered) return
        if (!state.canAutoSend) return
        if (state.isStreaming || state.failedTurn != null) return
        if (state.rows.isNotEmpty()) return
        if (!state.pendingNoteQuote.isNullOrBlank()) return

        autoOpeningTriggered = true
        viewModelScope.launch {
            val result = chatRepository.sendTurn(
                sessionId = sid,
                message = "",
                opening = true,
            )
            result.onFailure { err ->
                setLocalError(err)
            }
        }
    }

    /** V4: refreshes thread when returning to screen, skipping while a stream is active. */
    fun onResume() {
        val sid = localState.value.sessionId
        if (sid == null) {
            if (!localState.value.isInitializingSession) {
                initializeSession(existingSessionId = null)
            }
            return
        }
        val currentThread = threadState.value
        if (currentThread?.isStreaming == true) return
        if (initialLoadInFlight || currentThread?.isRefreshing == true) return

        viewModelScope.launch {
            if (threadState.value?.isStreaming == true) return@launch
            val result = chatRepository.loadThread(sid, forceRefresh = true)
            updateLocalState { it.copy(initialRefreshSettled = true) }
            if (result.isSuccess) {
                chatRepository.markRead(sid)
            } else {
                result.exceptionOrNull()?.let(::setLocalError)
            }
        }
    }

    fun onInputTextChanged(newText: String) {
        updateLocalState { state ->
            state.copy(inputText = newText.take(state.maxInputChars))
        }
    }

    fun clearPendingNoteQuote() {
        updateLocalState { it.copy(pendingNoteQuote = null) }
    }

    fun onImageSelected(uri: Uri) {
        val sid = localState.value.sessionId ?: run {
            updateLocalState {
                it.copy(
                    localErrorMessage = "Conversation is still loading. Try again in a moment.",
                    errorDismissed = false,
                )
            }
            return
        }
        if (localState.value.isUploadingImage) return

        viewModelScope.launch {
            updateLocalState {
                it.copy(
                    pendingImageUri = uri,
                    pendingImage = null,
                    isUploadingImage = true,
                    localErrorMessage = null,
                    localErrorKind = null,
                    errorDismissed = false,
                )
            }
            chatImageRepository.uploadImage(sessionId = sid, imageUri = uri)
                .onSuccess { uploaded ->
                    updateLocalState {
                        it.copy(
                            pendingImage = uploaded,
                            isUploadingImage = false,
                        )
                    }
                }
                .onFailure { err ->
                    updateLocalState {
                        it.copy(
                            pendingImage = null,
                            pendingImageUri = null,
                            isUploadingImage = false,
                            localErrorMessage = err.toUserMessage(),
                            localErrorKind = (err as? ChatErrorException)?.chatError,
                            errorDismissed = false,
                        )
                    }
                }
        }
    }

    fun clearPendingImage() {
        updateLocalState {
            it.copy(
                pendingImage = null,
                pendingImageUri = null,
                isUploadingImage = false,
            )
        }
    }

    fun sendMessage() {
        val currentLocal = localState.value
        val currentThread = threadState.value
        val sid = currentLocal.sessionId ?: return
        if (currentLocal.isUploadingImage || currentThread?.isStreaming == true) return

        val trimmed = currentLocal.inputText.trim()
        val attachment = currentLocal.pendingImage
        if (trimmed.isEmpty() && attachment == null) return

        val noteQuote = currentLocal.pendingNoteQuote
        autoOpeningTriggered = true

        updateLocalState {
            it.copy(
                inputText = "",
                pendingNoteQuote = null,
                pendingImage = null,
                pendingImageUri = null,
                localErrorMessage = null,
                localErrorKind = null,
                errorDismissed = false,
            )
        }

        viewModelScope.launch {
            // V3: wait until initial thread fetch settles before sending a turn with a note quote.
            if (!noteQuote.isNullOrBlank() && !_uiState.value.canAutoSend) {
                uiState.first { it.canAutoSend || it.errorBanner != null || it.errorKind != null }
                if (!_uiState.value.canAutoSend) {
                    updateLocalState {
                        it.copy(
                            inputText = trimmed,
                            pendingNoteQuote = noteQuote,
                            pendingImage = attachment,
                        )
                    }
                    return@launch
                }
            }

            val result = chatRepository.sendTurn(
                sessionId = sid,
                message = trimmed,
                opening = false,
                noteQuote = noteQuote,
                attachment = attachment,
            )
            result.onFailure { err ->
                setLocalError(err)
            }
        }
    }

    /** V1 / AC9: retries the preserved failed turn with its original `client_turn_id`. */
    fun retryFailedTurn() {
        val sid = localState.value.sessionId ?: return
        val thread = threadState.value ?: return
        if (thread.failedTurn == null || thread.isStreaming) return

        updateLocalState {
            it.copy(
                localErrorMessage = null,
                localErrorKind = null,
                errorDismissed = false,
            )
        }

        viewModelScope.launch {
            val result = chatRepository.retryTurn(sid)
            if (result.isSuccess) {
                chatRepository.markRead(sid)
            } else {
                result.exceptionOrNull()?.let(::setLocalError)
            }
        }
    }

    fun dismissError() {
        updateLocalState {
            it.copy(
                localErrorMessage = null,
                localErrorKind = null,
                errorDismissed = true,
            )
        }
    }

    /** AC12b + V2: only confirmed assistant messages may open [ReportReplySheet]. */
    fun requestReportMessage(messageKey: String) {
        val message = threadState.value?.messages?.firstOrNull { it.key == messageKey } ?: return
        if (message.role != MessageRole.ASSISTANT) return
        if (message.isPending || message.serverId.isNullOrBlank()) return

        updateLocalState { it.copy(reportTargetMessage = message) }
    }

    fun dismissReportSheet() {
        if (localState.value.isReporting) return
        updateLocalState { it.copy(reportTargetMessage = null) }
    }

    fun submitReport(reason: String) {
        val target = localState.value.reportTargetMessage ?: return
        val messageId = target.serverId?.takeIf { it.isNotBlank() } ?: return
        if (target.isPending || target.role != MessageRole.ASSISTANT) return

        val sid = localState.value.sessionId ?: return
        val trimmed = reason.trim()
        if (trimmed.length !in 1..MAX_REPORT_REASON_CHARS) {
            updateLocalState {
                it.copy(
                    localErrorMessage = "Report reason must be between 1 and $MAX_REPORT_REASON_CHARS characters.",
                    errorDismissed = false,
                )
            }
            return
        }

        viewModelScope.launch {
            updateLocalState { it.copy(isReporting = true) }
            chatRepository.reportMessage(
                sessionId = sid,
                messageId = messageId,
                reason = trimmed,
            ).onSuccess {
                updateLocalState {
                    it.copy(
                        isReporting = false,
                        reportTargetMessage = null,
                    )
                }
                _snackbarMessages.tryEmit("Report submitted. Thank you.")
            }.onFailure { err ->
                updateLocalState {
                    it.copy(
                        isReporting = false,
                        localErrorMessage = err.toUserMessage(),
                        localErrorKind = (err as? ChatErrorException)?.chatError,
                        errorDismissed = false,
                    )
                }
            }
        }
    }

    fun resolveImageUrl(attachmentPath: String) {
        if (attachmentPath.isBlank()) return
        if (localState.value.signedImageUrls.containsKey(attachmentPath)) return
        if (localState.value.failedImagePaths.contains(attachmentPath)) return
        if (!inFlightImagePaths.add(attachmentPath)) return

        viewModelScope.launch {
            try {
                chatImageRepository.getSignedUrl(attachmentPath)
                    .onSuccess { url ->
                        updateLocalState { state ->
                            state.copy(
                                signedImageUrls = state.signedImageUrls + (attachmentPath to url),
                                failedImagePaths = state.failedImagePaths - attachmentPath,
                            )
                        }
                    }
                    .onFailure {
                        updateLocalState { state ->
                            state.copy(failedImagePaths = state.failedImagePaths + attachmentPath)
                        }
                    }
            } finally {
                inFlightImagePaths.remove(attachmentPath)
            }
        }
    }

    fun retryImageUrl(attachmentPath: String) {
        updateLocalState { state ->
            state.copy(failedImagePaths = state.failedImagePaths - attachmentPath)
        }
        resolveImageUrl(attachmentPath)
    }

    fun toggleTheme() {
        val nextDark = !isDarkThemeState.value
        viewModelScope.launch {
            themePreferencesRepository.setDarkChatTheme(nextDark)
        }
    }

    private fun setLocalError(error: Throwable) {
        updateLocalState {
            it.copy(
                localErrorMessage = error.toUserMessage(),
                localErrorKind = (error as? ChatErrorException)?.chatError,
                errorDismissed = false,
            )
        }
    }

    private fun Throwable.toUserMessage(): String = when (this) {
        is ChatErrorException -> chatError.toDisplayMessage()
        else -> message?.takeIf { it.isNotBlank() } ?: "Something went wrong. Please try again."
    }

    companion object {
        const val MAX_REPORT_REASON_CHARS = 500
    }
}
