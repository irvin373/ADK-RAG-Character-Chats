package com.meetup.ragclient.ui.chats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meetup.ragclient.data.AuthRepository
import com.meetup.ragclient.data.ChatErrorException
import com.meetup.ragclient.data.ChatRepository
import com.meetup.ragclient.data.NotesRepository
import com.meetup.ragclient.data.toDisplayMessage
import com.meetup.ragclient.domain.logic.MAX_USER_NOTE_CHARS
import com.meetup.ragclient.domain.logic.NoteValidationResult
import com.meetup.ragclient.domain.logic.formatCharacterNoteText
import com.meetup.ragclient.domain.logic.noteQuoteOrNull
import com.meetup.ragclient.domain.logic.omitEmptyThreads
import com.meetup.ragclient.domain.logic.validateUserNote
import com.meetup.ragclient.domain.model.AuthState
import com.meetup.ragclient.domain.model.CharacterNote
import com.meetup.ragclient.domain.model.ChatCharacter
import com.meetup.ragclient.domain.model.ChatScenario
import com.meetup.ragclient.domain.model.ConversationSummary
import com.meetup.ragclient.domain.model.UserNote
import com.meetup.ragclient.domain.model.UserProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** State for the New Chat character & optional scenario modal sheet. */
data class CharacterPickerState(
    val isOpen: Boolean = false,
    val isLoadingCharacters: Boolean = false,
    val characters: List<ChatCharacter> = emptyList(),
    val selectedCharacter: ChatCharacter? = null,
    val isLoadingScenarios: Boolean = false,
    val scenarios: List<ChatScenario> = emptyList(),
    val isStartingSession: Boolean = false,
    val errorMessage: String? = null,
)

/** Combined UI state for [ChatsScreen]. */
data class ChatsUiState(
    val conversations: List<ConversationSummary> = emptyList(),
    val isConversationsDirty: Boolean = true,
    val isLoadingConversations: Boolean = false,
    val myNote: UserNote? = null,
    val characterNotes: List<CharacterNote> = emptyList(),
    val currentUser: UserProfile? = null,
    val pendingDeleteConversation: ConversationSummary? = null,
    val isDeletingConversation: Boolean = false,
    val isMyNoteComposerOpen: Boolean = false,
    val isMyNoteViewerOpen: Boolean = false,
    val isReplacingMyNote: Boolean = false,
    val isSubmittingMyNote: Boolean = false,
    val myNoteError: String? = null,
    val selectedCharacterNote: CharacterNote? = null,
    val isReplyingToNote: Boolean = false,
    val characterNoteError: String? = null,
    val characterPicker: CharacterPickerState = CharacterPickerState(),
    val errorBanner: String? = null,
)

private data class ChatsLocalState(
    val pendingDeleteConversation: ConversationSummary? = null,
    val isDeletingConversation: Boolean = false,
    val isMyNoteComposerOpen: Boolean = false,
    val isMyNoteViewerOpen: Boolean = false,
    val isReplacingMyNote: Boolean = false,
    val isSubmittingMyNote: Boolean = false,
    val myNoteError: String? = null,
    val selectedCharacterNote: CharacterNote? = null,
    val isReplyingToNote: Boolean = false,
    val characterNoteError: String? = null,
    val characterPicker: CharacterPickerState = CharacterPickerState(),
    val errorBanner: String? = null,
)

private fun Throwable.toReadableMessage(fallback: String): String =
    (this as? ChatErrorException)?.chatError?.toDisplayMessage()
        ?: message?.takeIf { it.isNotBlank() }
        ?: fallback

/**
 * Coordinates the Chats Home feed, V6 dirty refresh, swipe-to-delete confirmation,
 * "Your note" & character note sheets (AC11), and Character Picker modal.
 */
class ChatsViewModel(
    private val chatRepository: ChatRepository,
    private val notesRepository: NotesRepository,
    private val authRepository: AuthRepository,
) : ViewModel() {

    private val localState = MutableStateFlow(ChatsLocalState())

    val uiState: StateFlow<ChatsUiState> = combine(
        chatRepository.conversationsState,
        notesRepository.myNote,
        notesRepository.characterNotes,
        authRepository.authState,
        localState,
    ) { convState, myNote, charNotes, authState, local ->
        ChatsUiState(
            conversations = omitEmptyThreads(convState.conversations),
            isConversationsDirty = convState.isDirty,
            isLoadingConversations = convState.isLoading,
            myNote = myNote,
            characterNotes = charNotes,
            currentUser = (authState as? AuthState.Authenticated)?.user,
            pendingDeleteConversation = local.pendingDeleteConversation,
            isDeletingConversation = local.isDeletingConversation,
            isMyNoteComposerOpen = local.isMyNoteComposerOpen,
            isMyNoteViewerOpen = local.isMyNoteViewerOpen,
            isReplacingMyNote = local.isReplacingMyNote,
            isSubmittingMyNote = local.isSubmittingMyNote,
            myNoteError = local.myNoteError,
            selectedCharacterNote = local.selectedCharacterNote,
            isReplyingToNote = local.isReplyingToNote,
            characterNoteError = local.characterNoteError,
            characterPicker = local.characterPicker,
            errorBanner = local.errorBanner,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ChatsUiState(),
    )

    init {
        refreshIfDirty()
        refreshNotes()
    }

    /** V6: fetches conversations only when marked dirty and not already loading. */
    fun refreshIfDirty() {
        viewModelScope.launch {
            chatRepository.refreshConversationsIfDirty()
                .onFailure { error ->
                    localState.update {
                        it.copy(errorBanner = error.toReadableMessage("Could not load conversations."))
                    }
                }
        }
    }

    /** Explicitly reloads conversations and both notes feeds (e.g. pull-to-refresh). */
    fun refreshAll() {
        viewModelScope.launch {
            localState.update { it.copy(errorBanner = null) }
            chatRepository.refreshConversations()
                .onFailure { error ->
                    localState.update {
                        it.copy(errorBanner = error.toReadableMessage("Could not refresh conversations."))
                    }
                }
        }
        refreshNotes()
    }

    fun refreshNotes() {
        viewModelScope.launch {
            notesRepository.fetchMyNote()
            notesRepository.fetchCharacterNotes()
        }
    }

    fun clearErrorBanner() {
        localState.update { it.copy(errorBanner = null) }
    }

    // ---- Swipe-to-delete confirmation (V7 / AC12) ----

    fun requestDeleteConversation(conversation: ConversationSummary) {
        localState.update { it.copy(pendingDeleteConversation = conversation) }
    }

    fun dismissDeleteConversation() {
        if (localState.value.isDeletingConversation) return
        localState.update { it.copy(pendingDeleteConversation = null) }
    }

    fun confirmDeleteConversation() {
        val target = localState.value.pendingDeleteConversation ?: return
        if (localState.value.isDeletingConversation) return

        viewModelScope.launch {
            localState.update { it.copy(isDeletingConversation = true, errorBanner = null) }
            chatRepository.deleteSession(target.sessionId)
                .onSuccess {
                    localState.update {
                        it.copy(
                            pendingDeleteConversation = null,
                            isDeletingConversation = false,
                        )
                    }
                }
                .onFailure { error ->
                    localState.update {
                        it.copy(
                            pendingDeleteConversation = null,
                            isDeletingConversation = false,
                            errorBanner = error.toReadableMessage("Could not delete conversation."),
                        )
                    }
                }
        }
    }

    // ---- "Your note" sheets (AC11 / V9) ----

    fun openMyNote() {
        val hasNote = uiState.value.myNote != null
        localState.update {
            it.copy(
                isMyNoteViewerOpen = hasNote,
                isMyNoteComposerOpen = !hasNote,
                isReplacingMyNote = false,
                myNoteError = null,
            )
        }
    }

    fun openReplaceMyNote() {
        localState.update {
            it.copy(
                isMyNoteViewerOpen = false,
                isMyNoteComposerOpen = true,
                isReplacingMyNote = true,
                myNoteError = null,
            )
        }
    }

    fun dismissMyNoteSheets() {
        if (localState.value.isSubmittingMyNote) return
        localState.update {
            it.copy(
                isMyNoteViewerOpen = false,
                isMyNoteComposerOpen = false,
                isReplacingMyNote = false,
                myNoteError = null,
            )
        }
    }

    fun postMyNote(rawBody: String) {
        if (localState.value.isSubmittingMyNote) return
        val normalized = when (val result = validateUserNote(rawBody)) {
            is NoteValidationResult.Valid -> result.normalizedBody
            NoteValidationResult.Empty -> {
                localState.update { it.copy(myNoteError = "Note cannot be empty.") }
                return
            }
            is NoteValidationResult.TooLong -> {
                localState.update {
                    it.copy(myNoteError = "Note cannot exceed $MAX_USER_NOTE_CHARS characters.")
                }
                return
            }
        }

        viewModelScope.launch {
            localState.update { it.copy(isSubmittingMyNote = true, myNoteError = null) }
            notesRepository.postMyNote(normalized)
                .onSuccess {
                    localState.update {
                        it.copy(
                            isSubmittingMyNote = false,
                            isMyNoteComposerOpen = false,
                            isReplacingMyNote = false,
                            myNoteError = null,
                        )
                    }
                }
                .onFailure { error ->
                    localState.update {
                        it.copy(
                            isSubmittingMyNote = false,
                            myNoteError = error.toReadableMessage("Could not post note."),
                        )
                    }
                }
        }
    }

    fun deleteMyNote() {
        if (localState.value.isSubmittingMyNote) return
        viewModelScope.launch {
            localState.update { it.copy(isSubmittingMyNote = true, myNoteError = null) }
            notesRepository.deleteMyNote()
                .onSuccess {
                    localState.update {
                        it.copy(
                            isSubmittingMyNote = false,
                            isMyNoteViewerOpen = false,
                            myNoteError = null,
                        )
                    }
                }
                .onFailure { error ->
                    localState.update {
                        it.copy(
                            isSubmittingMyNote = false,
                            myNoteError = error.toReadableMessage("Could not delete note."),
                        )
                    }
                }
        }
    }

    // ---- Character Note Sheet (AC11) ----

    fun openCharacterNote(note: CharacterNote) {
        localState.update {
            it.copy(
                selectedCharacterNote = note,
                isReplyingToNote = false,
                characterNoteError = null,
            )
        }
    }

    fun dismissCharacterNote() {
        if (localState.value.isReplyingToNote) return
        localState.update {
            it.copy(
                selectedCharacterNote = null,
                characterNoteError = null,
            )
        }
    }

    fun replyToCharacterNote(
        note: CharacterNote,
        quickReply: String,
        onOpenChat: (characterId: String, sessionId: String?, noteQuote: String?) -> Unit,
    ) {
        if (localState.value.isReplyingToNote) return
        val noteQuote = noteQuoteOrNull(formatCharacterNoteText(note))
        val trimmedReply = quickReply.trim()

        viewModelScope.launch {
            localState.update { it.copy(isReplyingToNote = true, characterNoteError = null) }
            val sessionResult = chatRepository.startSession(
                characterId = note.characterId,
                scenarioId = null,
            )
            val sessionId = sessionResult.getOrElse { error ->
                localState.update {
                    it.copy(
                        isReplyingToNote = false,
                        characterNoteError = error.toReadableMessage("Could not open conversation."),
                    )
                }
                return@launch
            }

            if (trimmedReply.isNotEmpty()) {
                // V3: ensure the thread is loaded before sending a note-reply turn.
                val thread = chatRepository.observeThread(sessionId).value
                if (!thread.canAutoSend) {
                    val loadResult = chatRepository.loadThread(sessionId)
                    if (loadResult.isFailure) {
                        localState.update {
                            it.copy(
                                isReplyingToNote = false,
                                characterNoteError = loadResult.exceptionOrNull()
                                    ?.toReadableMessage("Could not load conversation.")
                                    ?: "Could not load conversation.",
                            )
                        }
                        return@launch
                    }
                }

                viewModelScope.launch {
                    chatRepository.sendTurn(
                        sessionId = sessionId,
                        message = trimmedReply,
                        opening = false,
                        noteQuote = noteQuote,
                        attachment = null,
                    )
                }
                localState.update {
                    it.copy(
                        selectedCharacterNote = null,
                        isReplyingToNote = false,
                        characterNoteError = null,
                    )
                }
                onOpenChat(note.characterId, sessionId, null)
            } else {
                localState.update {
                    it.copy(
                        selectedCharacterNote = null,
                        isReplyingToNote = false,
                        characterNoteError = null,
                    )
                }
                onOpenChat(note.characterId, sessionId, noteQuote)
            }
        }
    }

    // ---- Character Picker (New Chat) ----

    fun openCharacterPicker() {
        localState.update {
            it.copy(
                characterPicker = CharacterPickerState(
                    isOpen = true,
                    isLoadingCharacters = true,
                ),
            )
        }
        loadCharactersForPicker()
    }

    fun reloadCharactersForPicker() {
        localState.update {
            it.copy(
                characterPicker = it.characterPicker.copy(
                    isLoadingCharacters = true,
                    errorMessage = null,
                ),
            )
        }
        loadCharactersForPicker()
    }

    private fun loadCharactersForPicker() {
        viewModelScope.launch {
            chatRepository.fetchCharacters()
                .onSuccess { characters ->
                    val active = characters.filter { it.active }
                    localState.update {
                        it.copy(
                            characterPicker = it.characterPicker.copy(
                                isLoadingCharacters = false,
                                characters = active,
                                errorMessage = null,
                            ),
                        )
                    }
                }
                .onFailure { error ->
                    localState.update {
                        it.copy(
                            characterPicker = it.characterPicker.copy(
                                isLoadingCharacters = false,
                                errorMessage = error.toReadableMessage("Could not load characters."),
                            ),
                        )
                    }
                }
        }
    }

    fun dismissCharacterPicker() {
        if (localState.value.characterPicker.isStartingSession) return
        localState.update { it.copy(characterPicker = CharacterPickerState()) }
    }

    fun backToCharacterList() {
        if (localState.value.characterPicker.isStartingSession) return
        localState.update {
            it.copy(
                characterPicker = it.characterPicker.copy(
                    selectedCharacter = null,
                    scenarios = emptyList(),
                    isLoadingScenarios = false,
                    errorMessage = null,
                ),
            )
        }
    }

    fun selectCharacterForNewChat(
        character: ChatCharacter,
        onOpenChat: (characterId: String, sessionId: String?, noteQuote: String?) -> Unit,
    ) {
        if (localState.value.characterPicker.isStartingSession ||
            localState.value.characterPicker.isLoadingScenarios
        ) {
            return
        }
        viewModelScope.launch {
            localState.update {
                it.copy(
                    characterPicker = it.characterPicker.copy(
                        selectedCharacter = character,
                        isLoadingScenarios = true,
                        scenarios = emptyList(),
                        errorMessage = null,
                    ),
                )
            }
            chatRepository.fetchScenarios(character.id)
                .onSuccess { scenarios ->
                    val activeScenarios = scenarios.filter { it.active }
                    if (activeScenarios.isEmpty()) {
                        launchSessionAndNavigate(character, scenario = null, onOpenChat = onOpenChat)
                    } else {
                        localState.update {
                            it.copy(
                                characterPicker = it.characterPicker.copy(
                                    isLoadingScenarios = false,
                                    scenarios = activeScenarios,
                                    errorMessage = null,
                                ),
                            )
                        }
                    }
                }
                .onFailure { error ->
                    localState.update {
                        it.copy(
                            characterPicker = it.characterPicker.copy(
                                isLoadingScenarios = false,
                                errorMessage = error.toReadableMessage("Could not load scenarios."),
                            ),
                        )
                    }
                }
        }
    }

    fun startConversationWithScenario(
        character: ChatCharacter,
        scenario: ChatScenario?,
        onOpenChat: (characterId: String, sessionId: String?, noteQuote: String?) -> Unit,
    ) {
        if (localState.value.characterPicker.isStartingSession) return
        viewModelScope.launch {
            launchSessionAndNavigate(character, scenario, onOpenChat)
        }
    }

    private suspend fun launchSessionAndNavigate(
        character: ChatCharacter,
        scenario: ChatScenario?,
        onOpenChat: (characterId: String, sessionId: String?, noteQuote: String?) -> Unit,
    ) {
        localState.update {
            it.copy(
                characterPicker = it.characterPicker.copy(
                    isLoadingScenarios = false,
                    isStartingSession = true,
                    errorMessage = null,
                ),
            )
        }
        chatRepository.startSession(characterId = character.id, scenarioId = scenario?.id)
            .onSuccess { sessionId ->
                localState.update { it.copy(characterPicker = CharacterPickerState()) }
                onOpenChat(character.id, sessionId, null)
            }
            .onFailure { error ->
                localState.update {
                    it.copy(
                        characterPicker = it.characterPicker.copy(
                            isStartingSession = false,
                            errorMessage = error.toReadableMessage("Could not start conversation."),
                        ),
                    )
                }
            }
    }
}
