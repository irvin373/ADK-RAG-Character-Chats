package com.meetup.ragclient.ui.chat

import android.net.Uri
import com.meetup.ragclient.data.ChatErrorException
import com.meetup.ragclient.data.ChatImageRepository
import com.meetup.ragclient.data.ChatRepository
import com.meetup.ragclient.data.ThemePreferencesRepository
import com.meetup.ragclient.data.toDisplayMessage
import com.meetup.ragclient.domain.logic.ChatRow
import com.meetup.ragclient.domain.logic.RecentConversationsState
import com.meetup.ragclient.domain.logic.withCompletedTurn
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
import com.meetup.ragclient.ui.haptics.ChatHapticPerformer
import com.meetup.ragclient.ui.haptics.ChatHaptics
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = StandardTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val fixedClock = object : Clock {
        override fun now(): Instant = Instant.parse("2026-12-03T16:00:00Z")
    }

    @Test
    fun `V3 does not auto-send opening before thread finishes loading and refreshing`() = runTest {
        val chatRepo = FakeChatRepository()
        val gate = CompletableDeferred<Unit>()
        chatRepo.loadThreadGate = gate

        val viewModel = ChatViewModel(
            chatRepository = chatRepo,
            chatImageRepository = FakeChatImageRepository(),
            themePreferencesRepository = FakeThemePreferencesRepository(),
            characterId = "char-edward",
            initialSessionId = "sess-1",
            clock = fixedClock,
            timeZone = TimeZone.UTC,
        )

        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isLoaded)
        assertTrue(viewModel.uiState.value.isRefreshing)
        assertFalse(viewModel.uiState.value.canAutoSend)
        assertTrue(chatRepo.sentTurns.isEmpty())

        // Complete initial thread fetch with empty message history.
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isLoaded)
        assertFalse(viewModel.uiState.value.isRefreshing)
        assertTrue(viewModel.uiState.value.canAutoSend)
        assertEquals(1, chatRepo.sentTurns.size)
        assertEquals("", chatRepo.sentTurns.single().message)
        assertTrue(chatRepo.sentTurns.single().opening)
    }

    @Test
    fun `V3 holds initialNoteQuote reply until thread settles with canAutoSend`() = runTest {
        val chatRepo = FakeChatRepository()
        val gate = CompletableDeferred<Unit>()
        chatRepo.loadThreadGate = gate

        val viewModel = ChatViewModel(
            chatRepository = chatRepo,
            chatImageRepository = FakeChatImageRepository(),
            themePreferencesRepository = FakeThemePreferencesRepository(),
            characterId = "char-edward",
            initialSessionId = "sess-1",
            initialNoteQuote = "someone forgot the east wing keys",
            clock = fixedClock,
            timeZone = TimeZone.UTC,
        )

        advanceUntilIdle()
        assertEquals("someone forgot the east wing keys", viewModel.uiState.value.pendingNoteQuote)
        assertFalse(viewModel.uiState.value.canAutoSend)
        assertTrue(chatRepo.sentTurns.isEmpty())

        // Attempt sending while initial load is still in flight.
        viewModel.onInputTextChanged("was that about me?")
        viewModel.sendMessage()
        advanceUntilIdle()

        // Must NOT call sendTurn while thread is still refreshing.
        assertTrue(chatRepo.sentTurns.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.canAutoSend)
        assertEquals(1, chatRepo.sentTurns.size)
        val turn = chatRepo.sentTurns.single()
        assertFalse(turn.opening)
        assertEquals("was that about me?", turn.message)
        assertEquals("someone forgot the east wing keys", turn.noteQuote)
    }

    @Test
    fun `V4 refreshes with forceRefresh on open and resume, skips mid-stream, and marks read`() = runTest {
        val chatRepo = FakeChatRepository()
        chatRepo.seedMessages(
            "sess-1",
            listOf(
                ChatMessage(
                    key = "srv-1",
                    serverId = "srv-1",
                    isPending = false,
                    role = MessageRole.ASSISTANT,
                    segments = listOf(MessageSegment(SegmentType.DIALOGUE, "you're late")),
                    rawText = "you're late",
                    createdAt = Instant.parse("2026-12-03T15:00:00Z"),
                ),
            ),
        )

        val viewModel = ChatViewModel(
            chatRepository = chatRepo,
            chatImageRepository = FakeChatImageRepository(),
            themePreferencesRepository = FakeThemePreferencesRepository(),
            characterId = "char-edward",
            initialSessionId = "sess-1",
            clock = fixedClock,
            timeZone = TimeZone.UTC,
        )

        advanceUntilIdle()
        assertEquals(listOf("sess-1" to true), chatRepo.loadThreadCalls)
        assertEquals(listOf("sess-1"), chatRepo.markReadCalls)

        // Mid-stream: resume MUST skip loadThread (V4).
        chatRepo.setStreaming("sess-1", isStreaming = true)
        advanceUntilIdle()
        viewModel.onResume()
        advanceUntilIdle()
        assertEquals(1, chatRepo.loadThreadCalls.size)

        // Stream finishes: resume MUST trigger forceRefresh and markRead (V4 / AC10).
        chatRepo.setStreaming("sess-1", isStreaming = false)
        advanceUntilIdle()
        viewModel.onResume()
        advanceUntilIdle()

        assertEquals(
            listOf("sess-1" to true, "sess-1" to true),
            chatRepo.loadThreadCalls,
        )
        assertTrue(chatRepo.markReadCalls.size >= 2)
    }

    @Test
    fun `V1 and AC9 stream drop exposes Retry banner and retryFailedTurn reuses clientTurnId without duplicates`() = runTest {
        val chatRepo = FakeChatRepository()
        chatRepo.seedMessages(
            "sess-1",
            listOf(
                ChatMessage(
                    key = "srv-open",
                    serverId = "srv-open",
                    isPending = false,
                    role = MessageRole.ASSISTANT,
                    segments = listOf(MessageSegment(SegmentType.DIALOGUE, "morning")),
                    rawText = "morning",
                    createdAt = Instant.parse("2026-12-03T14:00:00Z"),
                ),
            ),
        )
        chatRepo.nextSendFailure = ChatError.NetworkError("Connection dropped mid-stream")

        val viewModel = ChatViewModel(
            chatRepository = chatRepo,
            chatImageRepository = FakeChatImageRepository(),
            themePreferencesRepository = FakeThemePreferencesRepository(),
            characterId = "char-edward",
            initialSessionId = "sess-1",
            clock = fixedClock,
            timeZone = TimeZone.UTC,
        )
        advanceUntilIdle()

        viewModel.onInputTextChanged("are you still at the office?")
        viewModel.sendMessage()
        advanceUntilIdle()

        val failedState = viewModel.uiState.value
        assertNotNull(failedState.failedTurn)
        assertEquals("Connection dropped mid-stream", failedState.errorBanner)
        val failedTurnId = failedState.failedTurn!!.clientTurnId

        // Trigger retry (AC9 / V1).
        viewModel.retryFailedTurn()
        advanceUntilIdle()

        assertEquals(listOf("sess-1"), chatRepo.retryTurnCalls)
        assertEquals(listOf(failedTurnId), chatRepo.retriedClientTurnIds)

        val recovered = viewModel.uiState.value
        assertNull(recovered.failedTurn)
        assertNull(recovered.errorBanner)

        val userBubbles = recovered.rows.filterIsInstance<ChatRow.MessageBubble>()
            .filter { it.role == MessageRole.USER }
        assertEquals(1, userBubbles.size)
        assertEquals("are you still at the office?", userBubbles.single().text)
        assertFalse(userBubbles.single().isPending)

        val assistantBubbles = recovered.rows.filterIsInstance<ChatRow.MessageBubble>()
            .filter { it.role == MessageRole.ASSISTANT }
        assertEquals(2, assistantBubbles.size)
    }

    @Test
    fun `429 DailyLimitReached surfaces clear error banner`() = runTest {
        val chatRepo = FakeChatRepository()
        chatRepo.seedMessages(
            "sess-1",
            listOf(
                ChatMessage(
                    key = "srv-open",
                    serverId = "srv-open",
                    isPending = false,
                    role = MessageRole.ASSISTANT,
                    segments = listOf(MessageSegment(SegmentType.DIALOGUE, "hi")),
                    rawText = "hi",
                    createdAt = Instant.parse("2026-12-03T14:00:00Z"),
                ),
            ),
        )
        chatRepo.nextSendFailure = ChatError.DailyLimitReached

        val viewModel = ChatViewModel(
            chatRepository = chatRepo,
            chatImageRepository = FakeChatImageRepository(),
            themePreferencesRepository = FakeThemePreferencesRepository(),
            characterId = "char-edward",
            initialSessionId = "sess-1",
            clock = fixedClock,
            timeZone = TimeZone.UTC,
        )
        advanceUntilIdle()

        viewModel.onInputTextChanged("one more message")
        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(ChatError.DailyLimitReached, viewModel.uiState.value.errorKind)
        assertEquals(ChatError.DailyLimitReached.toDisplayMessage(), viewModel.uiState.value.errorBanner)
    }

    @Test
    fun `AC8 image upload errors are surfaced cleanly and clear pending image`() = runTest {
        val chatRepo = FakeChatRepository()
        val imageRepo = FakeChatImageRepository()
        val fakeUri = createFakeAndroidUri()

        val viewModel = ChatViewModel(
            chatRepository = chatRepo,
            chatImageRepository = imageRepo,
            themePreferencesRepository = FakeThemePreferencesRepository(),
            characterId = "char-edward",
            initialSessionId = "sess-1",
            clock = fixedClock,
            timeZone = TimeZone.UTC,
        )
        advanceUntilIdle()

        for (error in listOf(ChatError.ImageRefused, ChatError.ImageTooLarge, ChatError.ReviewUnavailable)) {
            imageRepo.nextUploadResult = Result.failure(ChatErrorException(error))
            viewModel.onImageSelected(fakeUri)
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.isUploadingImage)
            assertNull(viewModel.uiState.value.pendingImage)
            assertNull(viewModel.uiState.value.pendingImageUri)
            assertEquals(error, viewModel.uiState.value.errorKind)
            assertEquals(error.toDisplayMessage(), viewModel.uiState.value.errorBanner)
        }

        // Successful upload attaches image to next sent turn.
        val uploaded = UploadedImage(path = "u1/sess-1/photo.jpg", width = 1024, height = 768)
        imageRepo.nextUploadResult = Result.success(uploaded)
        viewModel.onImageSelected(fakeUri)
        advanceUntilIdle()

        assertEquals(uploaded, viewModel.uiState.value.pendingImage)
        assertNull(viewModel.uiState.value.errorBanner)

        viewModel.sendMessage()
        advanceUntilIdle()

        assertEquals(uploaded, chatRepo.sentTurns.last().attachment)
        assertNull(viewModel.uiState.value.pendingImage)
    }

    @Test
    fun `AC12b and V2 reportMessage allowed only for confirmed assistant message and blocked on pending or user`() = runTest {
        val chatRepo = FakeChatRepository()
        chatRepo.seedMessages(
            "sess-1",
            listOf(
                ChatMessage(
                    key = "k-user",
                    serverId = "srv-user",
                    isPending = false,
                    role = MessageRole.USER,
                    segments = listOf(MessageSegment(SegmentType.DIALOGUE, "hello")),
                    rawText = "hello",
                    createdAt = Instant.parse("2026-12-03T14:00:00Z"),
                ),
                ChatMessage(
                    key = "k-asst-pending",
                    serverId = null,
                    isPending = true,
                    role = MessageRole.ASSISTANT,
                    segments = listOf(MessageSegment(SegmentType.DIALOGUE, "thinking...")),
                    rawText = "thinking...",
                    createdAt = Instant.parse("2026-12-03T14:01:00Z"),
                ),
                ChatMessage(
                    key = "k-asst-confirmed",
                    serverId = "srv-asst-1",
                    isPending = false,
                    role = MessageRole.ASSISTANT,
                    segments = listOf(MessageSegment(SegmentType.DIALOGUE, "good evening")),
                    rawText = "good evening",
                    createdAt = Instant.parse("2026-12-03T14:02:00Z"),
                ),
            ),
        )

        val viewModel = ChatViewModel(
            chatRepository = chatRepo,
            chatImageRepository = FakeChatImageRepository(),
            themePreferencesRepository = FakeThemePreferencesRepository(),
            characterId = "char-edward",
            initialSessionId = "sess-1",
            clock = fixedClock,
            timeZone = TimeZone.UTC,
        )
        advanceUntilIdle()

        // Blocked on user message.
        viewModel.requestReportMessage("k-user")
        assertNull(viewModel.uiState.value.reportTargetMessage)

        // V2: blocked on pending message.
        viewModel.requestReportMessage("k-asst-pending")
        assertNull(viewModel.uiState.value.reportTargetMessage)

        // Allowed on confirmed assistant message.
        val snackbarDeferred = async { viewModel.snackbarMessages.first() }
        viewModel.requestReportMessage("k-asst-confirmed")
        assertEquals("srv-asst-1", viewModel.uiState.value.reportTargetMessage?.serverId)

        viewModel.submitReport("  Inappropriate or offensive content  ")
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.reportTargetMessage)
        assertFalse(viewModel.uiState.value.isReporting)
        assertEquals(
            listOf(Triple("sess-1", "srv-asst-1", "Inappropriate or offensive content")),
            chatRepo.reportedMessages,
        )
        assertEquals("Report submitted. Thank you.", snackbarDeferred.await())
    }

    @Test
    fun `enforces maxInputChars from config, toggles theme, and updates live mood label`() = runTest {
        val chatRepo = FakeChatRepository().apply {
            config = ChatConfig(maxTurnsPerDay = 50, maxInputChars = 12)
            seedMessages(
                "sess-1",
                listOf(
                    ChatMessage(
                        key = "m1",
                        serverId = "m1",
                        isPending = false,
                        role = MessageRole.ASSISTANT,
                        segments = listOf(MessageSegment(SegmentType.DIALOGUE, "hey")),
                        rawText = "hey",
                        createdAt = Instant.parse("2026-12-03T14:00:00Z"),
                    ),
                ),
            )
        }
        val themeRepo = FakeThemePreferencesRepository(initialDark = true)

        val viewModel = ChatViewModel(
            chatRepository = chatRepo,
            chatImageRepository = FakeChatImageRepository(),
            themePreferencesRepository = themeRepo,
            characterId = "char-edward",
            initialSessionId = "sess-1",
            clock = fixedClock,
            timeZone = TimeZone.UTC,
        )
        advanceUntilIdle()

        viewModel.onInputTextChanged("12345678901234567890")
        assertEquals("123456789012", viewModel.uiState.value.inputText)

        assertTrue(viewModel.uiState.value.isDarkTheme)
        viewModel.toggleTheme()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isDarkTheme)

        chatRepo.updateMood("sess-1", "wounded")
        advanceUntilIdle()
        assertEquals("Feeling wounded", viewModel.uiState.value.moodLabel)
        assertEquals("#FF6B6B", viewModel.uiState.value.moodDotColorHex)
    }

    @Test
    fun `ChatHaptics ticks once per newly streamed word respecting throttle interval`() {
        var ticks = 0
        var clockMs = 1000L
        val haptics = ChatHaptics(
            performer = object : ChatHapticPerformer {
                override fun performTick() {
                    ticks++
                }

                override fun performConfirm() = Unit
                override fun performError() = Unit
            },
            minTickIntervalMs = 40L,
            nowMs = { clockMs },
        )

        haptics.onStreamingText("*He")
        assertEquals(1, ticks)

        // Same word continuing within throttle window -> no extra tick.
        clockMs += 10L
        haptics.onStreamingText("*He glances")
        assertEquals(1, ticks) // throttled (< 40ms)

        clockMs += 50L
        haptics.onStreamingText("*He glances up.*")
        assertEquals(2, ticks)

        clockMs += 50L
        haptics.onStreamingText("*He glances up.* bold")
        assertEquals(3, ticks)

        haptics.reset()
        clockMs += 50L
        haptics.onStreamingText("hello")
        assertEquals(4, ticks)
    }
}

private data class RecordedSendTurn(
    val sessionId: String,
    val message: String,
    val opening: Boolean,
    val noteQuote: String?,
    val attachment: UploadedImage?,
)

private class FakeChatRepository : ChatRepository {
    private val _conversationsState = MutableStateFlow(RecentConversationsState())
    override val conversationsState: StateFlow<RecentConversationsState> = _conversationsState.asStateFlow()

    private val threadFlows = mutableMapOf<String, MutableStateFlow<ThreadCacheState>>()

    var loadThreadGate: CompletableDeferred<Unit>? = null
    var nextSendFailure: ChatError? = null
    var config = ChatConfig(maxTurnsPerDay = 100, maxInputChars = 2000)

    val loadThreadCalls = mutableListOf<Pair<String, Boolean>>()
    val markReadCalls = mutableListOf<String>()
    val sentTurns = mutableListOf<RecordedSendTurn>()
    val retryTurnCalls = mutableListOf<String>()
    val retriedClientTurnIds = mutableListOf<String>()
    val reportedMessages = mutableListOf<Triple<String, String, String>>()

    private var turnCounter = 0

    private fun flowFor(sessionId: String): MutableStateFlow<ThreadCacheState> =
        threadFlows.getOrPut(sessionId) {
            MutableStateFlow(ThreadCacheState(sessionId = sessionId))
        }

    fun seedMessages(sessionId: String, messages: List<ChatMessage>) {
        flowFor(sessionId).update { state ->
            state.copy(
                session = ChatSession(
                    id = sessionId,
                    userId = "user-1",
                    characterId = "char-edward",
                    versionId = "ver-1",
                    mood = "curious",
                    moodLabel = "Feeling curious",
                    moodDot = "#34C759",
                    createdAt = Instant.parse("2026-12-03T12:00:00Z"),
                    updatedAt = Instant.parse("2026-12-03T12:00:00Z"),
                ),
                messages = messages,
            )
        }
    }

    fun setStreaming(sessionId: String, isStreaming: Boolean) {
        flowFor(sessionId).update { it.copy(isStreaming = isStreaming) }
    }

    fun updateMood(sessionId: String, moodSlug: String) {
        flowFor(sessionId).update { it.copy(currentMood = moodSlug) }
    }

    override fun observeThread(sessionId: String): StateFlow<ThreadCacheState> =
        flowFor(sessionId).asStateFlow()

    override suspend fun fetchCharacters(): Result<List<ChatCharacter>> = Result.success(
        listOf(
            ChatCharacter(
                id = "char-edward",
                storyId = 1L,
                slug = "edward",
                displayName = "Edward",
                active = true,
            ),
        ),
    )

    override suspend fun fetchScenarios(characterId: String): Result<List<ChatScenario>> =
        Result.success(emptyList())

    override suspend fun fetchMoods(): Result<List<ChatMood>> = Result.success(
        listOf(
            ChatMood("curious", "Feeling curious", "#34C759", 10),
            ChatMood("wounded", "Feeling wounded", "#FF6B6B", 60),
        ),
    )

    override suspend fun fetchConfig(): Result<ChatConfig> = Result.success(config)

    override suspend fun startSession(characterId: String, scenarioId: String?): Result<String> =
        Result.success("sess-started")

    override suspend fun loadThread(sessionId: String, forceRefresh: Boolean): Result<Unit> {
        loadThreadCalls.add(sessionId to forceRefresh)
        val flow = flowFor(sessionId)
        flow.update { it.copy(isRefreshing = true, error = null) }
        loadThreadGate?.await()
        flow.update { it.copy(isLoaded = true, isRefreshing = false) }
        return Result.success(Unit)
    }

    override suspend fun markRead(sessionId: String): Result<Unit> {
        markReadCalls.add(sessionId)
        return Result.success(Unit)
    }

    override suspend fun refreshConversations(): Result<List<ConversationSummary>> =
        Result.success(emptyList())

    override suspend fun refreshConversationsIfDirty(): Result<List<ConversationSummary>> =
        Result.success(emptyList())

    override suspend fun deleteSession(sessionId: String): Result<Unit> = Result.success(Unit)

    override suspend fun sendTurn(
        sessionId: String,
        message: String,
        opening: Boolean,
        noteQuote: String?,
        attachment: UploadedImage?,
    ): Result<Unit> {
        val flow = flowFor(sessionId)
        val current = flow.value
        if ((opening || !noteQuote.isNullOrBlank()) && !current.canAutoSend) {
            return Result.failure(IllegalStateException("V3 violated: thread not ready"))
        }

        sentTurns.add(RecordedSendTurn(sessionId, message, opening, noteQuote, attachment))
        val clientTurnId = "turn-${++turnCounter}"
        val optimisticUser = if (opening) {
            null
        } else {
            ChatMessage(
                key = "local-$clientTurnId",
                serverId = null,
                isPending = true,
                role = MessageRole.USER,
                segments = listOf(MessageSegment(SegmentType.DIALOGUE, message)),
                rawText = message,
                attachmentPath = attachment?.path,
                attachmentWidth = attachment?.width,
                attachmentHeight = attachment?.height,
                noteQuote = noteQuote,
                createdAt = Instant.parse("2026-12-03T15:59:00Z"),
            )
        }
        if (optimisticUser != null) {
            flow.update { it.copy(messages = it.messages + optimisticUser) }
        }

        val failure = nextSendFailure
        if (failure != null) {
            nextSendFailure = null
            flow.update {
                it.copy(
                    isStreaming = false,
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
            return Result.failure(ChatErrorException(failure))
        }

        flow.update { state ->
            state.copy(
                messages = withCompletedTurn(
                    messages = state.messages,
                    optimisticUserMessage = optimisticUser,
                    assistantMessageId = "asst-$turnCounter",
                    assistantSegments = listOf(MessageSegment(SegmentType.DIALOGUE, "reply")),
                    assistantRawText = "reply",
                    completedAt = Instant.parse("2026-12-03T15:59:30Z"),
                ),
                isStreaming = false,
                failedTurn = null,
                error = null,
            )
        }
        return Result.success(Unit)
    }

    override suspend fun retryTurn(sessionId: String): Result<Unit> {
        retryTurnCalls.add(sessionId)
        val flow = flowFor(sessionId)
        val failed = flow.value.failedTurn
            ?: return Result.failure(IllegalStateException("No failed turn"))
        retriedClientTurnIds.add(failed.clientTurnId)

        val existingOptimistic = failed.optimisticUserKey?.let { key ->
            flow.value.messages.firstOrNull { it.key == key }
        }
        flow.update { state ->
            state.copy(
                messages = withCompletedTurn(
                    messages = state.messages,
                    optimisticUserMessage = existingOptimistic,
                    assistantMessageId = "asst-retry-${++turnCounter}",
                    assistantSegments = listOf(MessageSegment(SegmentType.DIALOGUE, "still here.")),
                    assistantRawText = "still here.",
                    completedAt = Instant.parse("2026-12-03T16:00:00Z"),
                ),
                isStreaming = false,
                failedTurn = null,
                error = null,
            )
        }
        return Result.success(Unit)
    }

    override suspend fun reportMessage(
        sessionId: String,
        messageId: String,
        reason: String,
    ): Result<Unit> {
        reportedMessages.add(Triple(sessionId, messageId, reason))
        return Result.success(Unit)
    }
}

private class FakeChatImageRepository : ChatImageRepository {
    var nextUploadResult: Result<UploadedImage> = Result.success(
        UploadedImage(path = "u1/s1/default.jpg", width = 800, height = 600),
    )

    override suspend fun uploadImage(sessionId: String, imageUri: Uri): Result<UploadedImage> =
        nextUploadResult

    override suspend fun getSignedUrl(attachmentPath: String): Result<String> =
        Result.success("https://example.com/signed/$attachmentPath")

    override fun clearSignedUrlCache() = Unit
}

private class FakeThemePreferencesRepository(
    initialDark: Boolean = true,
) : ThemePreferencesRepository {
    private val state = MutableStateFlow(initialDark)
    override val isDarkChatTheme: Flow<Boolean> = state.asStateFlow()

    override suspend fun setDarkChatTheme(isDark: Boolean) {
        state.value = isDark
    }
}

/**
 * Allocates a concrete subclass of [android.net.Uri] in pure JVM tests without Robolectric
 * or Mockito, overriding [equals]/[hashCode]/[toString] so Android stub methods never throw.
 */
private fun createFakeAndroidUri(): Uri {
    val bytes = buildFakeUriClassBytes()
    val loader = object : ClassLoader(Uri::class.java.classLoader) {
        fun load(): Class<*> = defineClass("FakeTestAndroidUri", bytes, 0, bytes.size)
    }
    val clazz = loader.load()
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
    return allocateMethod.invoke(theUnsafe, clazz) as Uri
}

private fun buildFakeUriClassBytes(): ByteArray {
    val baos = ByteArrayOutputStream()
    val out = DataOutputStream(baos)

    // Constant pool indices (1-based):
    // 1: Utf8 "FakeTestAndroidUri"
    // 2: Class #1
    // 3: Utf8 "android/net/Uri"
    // 4: Class #3
    // 5: Utf8 "Code"
    // 6: Utf8 "equals"
    // 7: Utf8 "(Ljava/lang/Object;)Z"
    // 8: Utf8 "hashCode"
    // 9: Utf8 "()I"
    // 10: Utf8 "java/lang/System"
    // 11: Class #10
    // 12: Utf8 "identityHashCode"
    // 13: Utf8 "(Ljava/lang/Object;)I"
    // 14: NameAndType #12:#13
    // 15: Methodref #11.#14
    // 16: Utf8 "toString"
    // 17: Utf8 "()Ljava/lang/String;"
    // 18: Utf8 "content://test/photo.jpg"
    // 19: String #18
    out.writeInt(0xCAFEBABE.toInt())
    out.writeShort(0) // minor
    out.writeShort(49) // major Java 5 (no StackMapTable required)
    out.writeShort(20) // constant_pool_count = 19 + 1

    fun writeUtf8(s: String) {
        out.writeByte(1)
        out.writeUTF(s)
    }
    fun writeClass(utf8Idx: Int) {
        out.writeByte(7)
        out.writeShort(utf8Idx)
    }

    writeUtf8("FakeTestAndroidUri")       // 1
    writeClass(1)                          // 2
    writeUtf8("android/net/Uri")          // 3
    writeClass(3)                          // 4
    writeUtf8("Code")                      // 5
    writeUtf8("equals")                    // 6
    writeUtf8("(Ljava/lang/Object;)Z")     // 7
    writeUtf8("hashCode")                  // 8
    writeUtf8("()I")                       // 9
    writeUtf8("java/lang/System")          // 10
    writeClass(10)                         // 11
    writeUtf8("identityHashCode")          // 12
    writeUtf8("(Ljava/lang/Object;)I")     // 13
    out.writeByte(12); out.writeShort(12); out.writeShort(13) // 14 NameAndType
    out.writeByte(10); out.writeShort(11); out.writeShort(14) // 15 Methodref
    writeUtf8("toString")                  // 16
    writeUtf8("()Ljava/lang/String;")      // 17
    writeUtf8("content://test/photo.jpg")  // 18
    out.writeByte(8); out.writeShort(18)   // 19 String

    out.writeShort(0x0011) // ACC_PUBLIC | ACC_FINAL
    out.writeShort(2) // this_class
    out.writeShort(4) // super_class
    out.writeShort(0) // interfaces_count
    out.writeShort(0) // fields_count
    out.writeShort(3) // methods_count

    fun writeMethod(nameIdx: Int, descIdx: Int, maxStack: Int, maxLocals: Int, code: ByteArray) {
        out.writeShort(0x0001) // ACC_PUBLIC
        out.writeShort(nameIdx)
        out.writeShort(descIdx)
        out.writeShort(1) // attributes_count
        out.writeShort(5) // "Code"
        out.writeInt(12 + code.size)
        out.writeShort(maxStack)
        out.writeShort(maxLocals)
        out.writeInt(code.size)
        out.write(code)
        out.writeShort(0) // exception_table_length
        out.writeShort(0) // code attributes_count
    }

    // equals(Object): return this == o;
    writeMethod(
        nameIdx = 6,
        descIdx = 7,
        maxStack = 2,
        maxLocals = 2,
        code = byteArrayOf(0x2A, 0x2B, 0xA6.toByte(), 0x00, 0x05, 0x04, 0xAC.toByte(), 0x03, 0xAC.toByte()),
    )
    // hashCode(): return System.identityHashCode(this);
    writeMethod(
        nameIdx = 8,
        descIdx = 9,
        maxStack = 1,
        maxLocals = 1,
        code = byteArrayOf(0x2A, 0xB8.toByte(), 0x00, 0x0F, 0xAC.toByte()),
    )
    // toString(): return "content://test/photo.jpg";
    writeMethod(
        nameIdx = 16,
        descIdx = 17,
        maxStack = 1,
        maxLocals = 1,
        code = byteArrayOf(0x12, 0x13, 0xB0.toByte()),
    )

    out.writeShort(0) // class attributes_count
    out.flush()
    return baos.toByteArray()
}
