package com.meetup.ragclient.ui.chats

import com.meetup.ragclient.data.AuthRepository
import com.meetup.ragclient.data.ChatErrorException
import com.meetup.ragclient.data.ChatRepository
import com.meetup.ragclient.data.NotesRepository
import com.meetup.ragclient.domain.logic.NoteValidationResult
import com.meetup.ragclient.domain.logic.RecentConversationsState
import com.meetup.ragclient.domain.logic.applyFetchedConversations
import com.meetup.ragclient.domain.logic.markConversationsDirtyOnCompletedTurn
import com.meetup.ragclient.domain.logic.removeConversationOnDelete
import com.meetup.ragclient.domain.logic.shouldRefreshConversations
import com.meetup.ragclient.domain.logic.validateUserNote
import com.meetup.ragclient.domain.logic.zeroUnreadOnSessionRead
import com.meetup.ragclient.domain.model.AuthState
import com.meetup.ragclient.domain.model.CharacterNote
import com.meetup.ragclient.domain.model.ChatCharacter
import com.meetup.ragclient.domain.model.ChatConfig
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.ChatMood
import com.meetup.ragclient.domain.model.ChatScenario
import com.meetup.ragclient.domain.model.ConversationSummary
import com.meetup.ragclient.domain.model.NoteKind
import com.meetup.ragclient.domain.model.NoteTone
import com.meetup.ragclient.domain.model.ThreadCacheState
import com.meetup.ragclient.domain.model.UploadedImage
import com.meetup.ragclient.domain.model.UserNote
import com.meetup.ragclient.domain.model.UserProfile
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.Instant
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
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

class ChatsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val t1 = Instant.parse("2026-12-03T10:00:00Z")
    private val t2 = Instant.parse("2026-12-03T11:00:00Z")
    private val t3 = Instant.parse("2026-12-03T12:00:00Z")

    private fun summary(
        sessionId: String,
        characterId: String = "char-$sessionId",
        characterName: String = "Character $sessionId",
        lastMessage: String = "hello",
        lastMessageAt: Instant = t1,
        unreadCount: Int = 0,
    ) = ConversationSummary(
        sessionId = sessionId,
        characterId = characterId,
        characterSlug = characterName.lowercase(),
        characterName = characterName,
        storyTitle = "Fullmetal Alchemist",
        lastMessage = lastMessage,
        lastMessageAt = lastMessageAt,
        unreadCount = unreadCount,
    )

    @Test
    fun `V6 dirty invalidation triggers refresh and skips clean refreshes`() = runTest {
        val chatRepo = FakeChatRepository(
            backendConversations = mutableListOf(
                summary("s1", lastMessage = "first reply", lastMessageAt = t1),
                summary("s-empty", lastMessage = "   ", lastMessageAt = t2),
            ),
        )
        val notesRepo = FakeNotesRepository()
        val authRepo = FakeAuthRepository()

        val vm = ChatsViewModel(chatRepo, notesRepo, authRepo)

        // Initial dirty state triggered one fetch; empty thread was omitted.
        assertEquals(1, chatRepo.refreshCount)
        assertEquals(listOf("s1"), vm.uiState.value.conversations.map { it.sessionId })
        assertFalse(vm.uiState.value.isConversationsDirty)

        // Calling refreshIfDirty while clean must NOT trigger a redundant fetch.
        vm.refreshIfDirty()
        assertEquals(1, chatRepo.refreshCount)

        // Completing a turn in a new session marks conversations dirty (V6).
        chatRepo.backendConversations.add(
            summary("s2", characterId = "char-2", characterName = "Alphonse", lastMessage = "new thread", lastMessageAt = t3),
        )
        chatRepo.simulateTurnCompleted()
        assertTrue(vm.uiState.value.isConversationsDirty)

        // Returning to Chats refreshes and surfaces the new conversation sorted newest-first.
        vm.refreshIfDirty()
        assertEquals(2, chatRepo.refreshCount)
        assertFalse(vm.uiState.value.isConversationsDirty)
        assertEquals(listOf("s2", "s1"), vm.uiState.value.conversations.map { it.sessionId })
    }

    @Test
    fun `V7 AC12 delete confirmation removes conversation and cancel preserves it`() = runTest {
        val s1 = summary("s1", characterName = "Edward", lastMessageAt = t2)
        val s2 = summary("s2", characterName = "Alphonse", lastMessageAt = t1)
        val chatRepo = FakeChatRepository(backendConversations = mutableListOf(s1, s2))
        val vm = ChatsViewModel(chatRepo, FakeNotesRepository(), FakeAuthRepository())

        // Swipe-to-dismiss sets pendingDeleteConversation without deleting yet.
        vm.requestDeleteConversation(s1)
        assertEquals(s1, vm.uiState.value.pendingDeleteConversation)
        assertTrue(chatRepo.deletedSessionIds.isEmpty())

        // Cancelling clears confirmation state and leaves both conversations intact.
        vm.dismissDeleteConversation()
        assertNull(vm.uiState.value.pendingDeleteConversation)
        assertEquals(listOf("s1", "s2"), vm.uiState.value.conversations.map { it.sessionId })

        // Confirming calls deleteSession and removes the row from uiState.
        vm.requestDeleteConversation(s1)
        vm.confirmDeleteConversation()
        assertEquals(listOf("s1"), chatRepo.deletedSessionIds)
        assertNull(vm.uiState.value.pendingDeleteConversation)
        assertEquals(listOf("s2"), vm.uiState.value.conversations.map { it.sessionId })
    }

    @Test
    fun `V7 delete failure surfaces error banner and keeps conversation`() = runTest {
        val s1 = summary("s1", characterName = "Edward", lastMessageAt = t2)
        val chatRepo = FakeChatRepository(backendConversations = mutableListOf(s1)).apply {
            failDelete = true
        }
        val vm = ChatsViewModel(chatRepo, FakeNotesRepository(), FakeAuthRepository())

        vm.requestDeleteConversation(s1)
        vm.confirmDeleteConversation()

        assertNull(vm.uiState.value.pendingDeleteConversation)
        assertNotNull(vm.uiState.value.errorBanner)
        assertEquals(listOf("s1"), vm.uiState.value.conversations.map { it.sessionId })
    }

    @Test
    fun `AC11 post replace and delete user note enforces 1 to 100 char validation`() = runTest {
        val notesRepo = FakeNotesRepository(now = t2)
        val vm = ChatsViewModel(FakeChatRepository(), notesRepo, FakeAuthRepository())

        // Empty / whitespace note rejected before reaching repository.
        vm.openMyNote()
        assertTrue(vm.uiState.value.isMyNoteComposerOpen)
        vm.postMyNote("   \n\t ")
        assertEquals(0, notesRepo.postedBodies.size)
        assertNotNull(vm.uiState.value.myNoteError)
        assertTrue(vm.uiState.value.isMyNoteComposerOpen)

        // 101 characters rejected before reaching repository.
        vm.postMyNote("a".repeat(101))
        assertEquals(0, notesRepo.postedBodies.size)
        assertNotNull(vm.uiState.value.myNoteError)

        // Exact 100 code points (emoji) with surrounding whitespace is trimmed and accepted.
        val hundredEmoji = "🔥".repeat(100)
        vm.postMyNote("  $hundredEmoji  ")
        assertEquals(listOf(hundredEmoji), notesRepo.postedBodies)
        assertFalse(vm.uiState.value.isMyNoteComposerOpen)
        assertEquals(hundredEmoji, vm.uiState.value.myNote?.body)

        // Tapping Your note while live opens viewer, then Replace opens composer and updates note.
        vm.openMyNote()
        assertTrue(vm.uiState.value.isMyNoteViewerOpen)
        vm.openReplaceMyNote()
        assertFalse(vm.uiState.value.isMyNoteViewerOpen)
        assertTrue(vm.uiState.value.isMyNoteComposerOpen)
        assertTrue(vm.uiState.value.isReplacingMyNote)

        vm.postMyNote("  heading to dinner  ")
        assertEquals("heading to dinner", vm.uiState.value.myNote?.body)
        assertFalse(vm.uiState.value.isMyNoteComposerOpen)

        // Deleting removes note and closes viewer.
        vm.openMyNote()
        assertTrue(vm.uiState.value.isMyNoteViewerOpen)
        vm.deleteMyNote()
        assertEquals(1, notesRepo.deleteCount)
        assertNull(vm.uiState.value.myNote)
        assertFalse(vm.uiState.value.isMyNoteViewerOpen)
    }

    @Test
    fun `AC11 replying to character note starts session and navigates with noteQuote`() = runTest {
        val textNote = CharacterNote(
            id = "note-text",
            characterId = "char-edward",
            characterSlug = "edward",
            characterName = "Edward",
            kind = NoteKind.TEXT,
            body = "ledgers never sleep",
            postedAt = t1,
            tone = NoteTone.MUNDANE,
        )
        val musicNote = CharacterNote(
            id = "note-music",
            characterId = "char-alphonse",
            characterSlug = "alphonse",
            characterName = "Alphonse",
            kind = NoteKind.MUSIC,
            songTitle = "After Hours",
            artist = "The Weeknd",
            postedAt = t2,
            tone = NoteTone.DRAMA,
        )
        val chatRepo = FakeChatRepository()
        val notesRepo = FakeNotesRepository(initialCharacterNotes = listOf(textNote, musicNote))
        val vm = ChatsViewModel(chatRepo, notesRepo, FakeAuthRepository())

        val navigations = mutableListOf<Triple<String, String?, String?>>()

        // 1. Blank quick-reply opens chat with quoted text note.
        vm.openCharacterNote(textNote)
        assertEquals(textNote, vm.uiState.value.selectedCharacterNote)
        vm.replyToCharacterNote(textNote, quickReply = "") { charId, sessionId, quote ->
            navigations.add(Triple(charId, sessionId, quote))
        }

        assertNull(vm.uiState.value.selectedCharacterNote)
        assertEquals(listOf("char-edward" to null), chatRepo.startedSessions)
        assertEquals(
            listOf(Triple("char-edward", "session-1", "ledgers never sleep")),
            navigations,
        )

        // 2. Music note formats "Song · Artist" as noteQuote when navigating.
        vm.openCharacterNote(musicNote)
        vm.replyToCharacterNote(musicNote, quickReply = "   ") { charId, sessionId, quote ->
            navigations.add(Triple(charId, sessionId, quote))
        }
        assertEquals(
            Triple("char-alphonse", "session-2", "After Hours · The Weeknd"),
            navigations.last(),
        )

        // 3. Non-blank quick-reply ensures thread loaded (V3), sends turn with noteQuote, and opens chat.
        vm.openCharacterNote(textNote)
        vm.replyToCharacterNote(textNote, quickReply = "get some rest") { charId, sessionId, quote ->
            navigations.add(Triple(charId, sessionId, quote))
        }

        assertTrue(chatRepo.loadedThreadIds.contains("session-3"))
        assertEquals(
            listOf(
                SentTurnRecord(
                    sessionId = "session-3",
                    message = "get some rest",
                    noteQuote = "ledgers never sleep",
                ),
            ),
            chatRepo.sentTurns,
        )
        assertEquals(Triple("char-edward", "session-3", null), navigations.last())
    }

    @Test
    fun `character picker supports direct start and optional scenario selection`() = runTest {
        val edward = ChatCharacter(id = "c1", storyId = 1L, slug = "edward", displayName = "Edward")
        val alphonse = ChatCharacter(id = "c2", storyId = 1L, slug = "alphonse", displayName = "Alphonse")
        val scenario = ChatScenario(
            id = "sc1",
            versionId = "v1",
            characterId = "c2",
            slug = "balcony",
            title = "Midnight on the Balcony",
            location = "North Wing",
            playerRole = "Guest",
        )
        val chatRepo = FakeChatRepository(
            characters = listOf(edward, alphonse),
            scenariosByCharacter = mapOf(
                "c1" to emptyList(),
                "c2" to listOf(scenario),
            ),
        )
        val vm = ChatsViewModel(chatRepo, FakeNotesRepository(), FakeAuthRepository())
        val opened = mutableListOf<Triple<String, String?, String?>>()

        // Opening picker loads active characters.
        vm.openCharacterPicker()
        assertTrue(vm.uiState.value.characterPicker.isOpen)
        assertEquals(listOf(edward, alphonse), vm.uiState.value.characterPicker.characters)

        // Character with no scenarios starts session directly.
        vm.selectCharacterForNewChat(edward) { c, s, q -> opened.add(Triple(c, s, q)) }
        assertFalse(vm.uiState.value.characterPicker.isOpen)
        assertEquals(listOf("c1" to null), chatRepo.startedSessions)
        assertEquals(listOf(Triple("c1", "session-1", null)), opened)

        // Character with active scenarios shows scenarios, then picking one passes scenarioId.
        vm.openCharacterPicker()
        vm.selectCharacterForNewChat(alphonse) { c, s, q -> opened.add(Triple(c, s, q)) }
        assertTrue(vm.uiState.value.characterPicker.isOpen)
        assertEquals(alphonse, vm.uiState.value.characterPicker.selectedCharacter)
        assertEquals(listOf(scenario), vm.uiState.value.characterPicker.scenarios)

        vm.startConversationWithScenario(alphonse, scenario) { c, s, q -> opened.add(Triple(c, s, q)) }
        assertFalse(vm.uiState.value.characterPicker.isOpen)
        assertEquals("c2" to "sc1", chatRepo.startedSessions.last())
        assertEquals(Triple("c2", "session-2", null), opened.last())
    }
}

private data class SentTurnRecord(
    val sessionId: String,
    val message: String,
    val noteQuote: String?,
)

private class FakeAuthRepository : AuthRepository {
    private val _authState = MutableStateFlow<AuthState>(
        AuthState.Authenticated(
            UserProfile(
                id = "user-1",
                displayName = "Alex Morgan",
                email = "alex@example.com",
            ),
        ),
    )
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()
    override val isConfigured: Boolean = true
    override val googleWebClientId: String = "test-web-client-id"

    override suspend fun signInWithGoogleIdToken(idToken: String, rawNonce: String?): Result<UserProfile> =
        Result.success((_authState.value as AuthState.Authenticated).user)

    override suspend fun currentAccessToken(): String = "fake-jwt"
    override suspend fun currentUserId(): String = "user-1"
    override suspend fun signOut(): Result<Unit> = Result.success(Unit)
    override suspend fun deleteAccount(): Result<Unit> = Result.success(Unit)
}

private class FakeNotesRepository(
    private val now: Instant = Instant.parse("2026-12-03T12:00:00Z"),
    initialCharacterNotes: List<CharacterNote> = emptyList(),
    initialMyNote: UserNote? = null,
) : NotesRepository {

    private val _characterNotes = MutableStateFlow(initialCharacterNotes)
    override val characterNotes: StateFlow<List<CharacterNote>> = _characterNotes.asStateFlow()

    private val _myNote = MutableStateFlow(initialMyNote)
    override val myNote: StateFlow<UserNote?> = _myNote.asStateFlow()

    val postedBodies = mutableListOf<String>()
    var deleteCount = 0

    override suspend fun fetchCharacterNotes(): Result<List<CharacterNote>> =
        Result.success(_characterNotes.value)

    override suspend fun fetchMyNote(): Result<UserNote?> =
        Result.success(_myNote.value)

    override suspend fun postMyNote(body: String): Result<String> = runCatching {
        val normalized = when (val validation = validateUserNote(body)) {
            is NoteValidationResult.Valid -> validation.normalizedBody
            NoteValidationResult.Empty -> throw IllegalArgumentException("Note cannot be empty")
            is NoteValidationResult.TooLong -> throw IllegalArgumentException("Note too long")
        }
        postedBodies.add(normalized)
        val noteId = "user-note-${postedBodies.size}"
        _myNote.value = UserNote(
            id = noteId,
            body = normalized,
            postedAt = now,
            expiresAt = now + 24.hours,
            answered = false,
        )
        noteId
    }

    override suspend fun deleteMyNote(): Result<Unit> {
        deleteCount += 1
        _myNote.value = null
        return Result.success(Unit)
    }
}

private class FakeChatRepository(
    val backendConversations: MutableList<ConversationSummary> = mutableListOf(),
    private val characters: List<ChatCharacter> = emptyList(),
    private val scenariosByCharacter: Map<String, List<ChatScenario>> = emptyMap(),
) : ChatRepository {

    private val _conversationsState = MutableStateFlow(RecentConversationsState())
    override val conversationsState: StateFlow<RecentConversationsState> =
        _conversationsState.asStateFlow()

    private val threads = mutableMapOf<String, MutableStateFlow<ThreadCacheState>>()
    private var nextSessionSeq = 0

    var refreshCount = 0
    var failDelete = false
    val deletedSessionIds = mutableListOf<String>()
    val startedSessions = mutableListOf<Pair<String, String?>>()
    val loadedThreadIds = mutableListOf<String>()
    val sentTurns = mutableListOf<SentTurnRecord>()

    private fun threadFlow(sessionId: String): MutableStateFlow<ThreadCacheState> =
        threads.getOrPut(sessionId) {
            MutableStateFlow(ThreadCacheState(sessionId = sessionId))
        }

    fun simulateTurnCompleted() {
        _conversationsState.update { state ->
            markConversationsDirtyOnCompletedTurn(state)
        }
    }

    override fun observeThread(sessionId: String): StateFlow<ThreadCacheState> =
        threadFlow(sessionId).asStateFlow()

    override suspend fun fetchCharacters(): Result<List<ChatCharacter>> =
        Result.success(characters)

    override suspend fun fetchScenarios(characterId: String): Result<List<ChatScenario>> =
        Result.success(scenariosByCharacter[characterId].orEmpty())

    override suspend fun fetchMoods(): Result<List<ChatMood>> =
        Result.success(emptyList())

    override suspend fun fetchConfig(): Result<ChatConfig> =
        Result.success(ChatConfig())

    override suspend fun startSession(characterId: String, scenarioId: String?): Result<String> {
        startedSessions.add(characterId to scenarioId)
        nextSessionSeq += 1
        return Result.success("session-$nextSessionSeq")
    }

    override suspend fun loadThread(sessionId: String, forceRefresh: Boolean): Result<Unit> {
        loadedThreadIds.add(sessionId)
        threadFlow(sessionId).update {
            it.copy(isLoaded = true, isRefreshing = false)
        }
        return Result.success(Unit)
    }

    override suspend fun markRead(sessionId: String): Result<Unit> {
        _conversationsState.update { zeroUnreadOnSessionRead(it, sessionId) }
        return Result.success(Unit)
    }

    override suspend fun refreshConversations(): Result<List<ConversationSummary>> {
        refreshCount += 1
        _conversationsState.update { state ->
            applyFetchedConversations(state, backendConversations.toList())
        }
        return Result.success(_conversationsState.value.conversations)
    }

    override suspend fun refreshConversationsIfDirty(): Result<List<ConversationSummary>> =
        if (shouldRefreshConversations(_conversationsState.value)) {
            refreshConversations()
        } else {
            Result.success(_conversationsState.value.conversations)
        }

    override suspend fun deleteSession(sessionId: String): Result<Unit> {
        if (failDelete) {
            return Result.failure(ChatErrorException(ChatError.ServerError(500, "delete_failed", "Delete failed")))
        }
        deletedSessionIds.add(sessionId)
        backendConversations.removeAll { it.sessionId == sessionId }
        _conversationsState.update { state ->
            removeConversationOnDelete(state, sessionId)
        }
        threads.remove(sessionId)
        return Result.success(Unit)
    }

    override suspend fun sendTurn(
        sessionId: String,
        message: String,
        opening: Boolean,
        noteQuote: String?,
        attachment: UploadedImage?,
    ): Result<Unit> {
        val current = threadFlow(sessionId).value
        if ((opening || !noteQuote.isNullOrBlank()) && !current.canAutoSend) {
            return Result.failure(IllegalStateException("V3 violated: thread not loaded"))
        }
        sentTurns.add(SentTurnRecord(sessionId = sessionId, message = message, noteQuote = noteQuote))
        return Result.success(Unit)
    }

    override suspend fun retryTurn(sessionId: String): Result<Unit> = Result.success(Unit)

    override suspend fun reportMessage(sessionId: String, messageId: String, reason: String): Result<Unit> =
        Result.success(Unit)
}
