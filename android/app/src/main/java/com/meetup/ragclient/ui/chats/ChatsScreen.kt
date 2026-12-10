package com.meetup.ragclient.ui.chats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meetup.ragclient.domain.model.CharacterNote
import com.meetup.ragclient.domain.model.ConversationSummary
import com.meetup.ragclient.domain.model.NoteKind
import com.meetup.ragclient.domain.model.NoteTone
import com.meetup.ragclient.domain.model.UserNote
import com.meetup.ragclient.domain.model.UserProfile
import com.meetup.ragclient.ui.components.CharacterAvatar
import com.meetup.ragclient.ui.notes.CharacterNoteSheet
import com.meetup.ragclient.ui.notes.MyNoteComposerSheet
import com.meetup.ragclient.ui.notes.MyNoteViewerSheet
import com.meetup.ragclient.ui.notes.NotesRow
import kotlin.time.Duration.Companion.hours
import kotlinx.datetime.Instant
import org.koin.androidx.compose.koinViewModel

/**
 * Chats Home screen hosting the TopAppBar, [NotesRow], V6 conversation list with
 * swipe-to-delete confirmation, empty state, and note / character picker bottom sheets.
 */
@Composable
fun ChatsScreen(
    onOpenChat: (characterId: String, sessionId: String?, noteQuote: String?) -> Unit,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ChatsViewModel = koinViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshIfDirty()
        viewModel.refreshNotes()
    }

    LaunchedEffect(uiState.isConversationsDirty) {
        if (uiState.isConversationsDirty) {
            viewModel.refreshIfDirty()
        }
    }

    ChatsContent(
        state = uiState,
        onOpenChat = onOpenChat,
        onOpenAccount = onOpenAccount,
        onRefreshAll = viewModel::refreshAll,
        onClearError = viewModel::clearErrorBanner,
        onNewChatClick = viewModel::openCharacterPicker,
        onMyNoteClick = viewModel::openMyNote,
        onCharacterNoteClick = viewModel::openCharacterNote,
        onRequestDeleteConversation = viewModel::requestDeleteConversation,
        modifier = modifier,
    )

    val pendingDelete = uiState.pendingDeleteConversation
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteConversation,
            title = { Text("Delete conversation?") },
            text = {
                Text(
                    "This permanently deletes your chat history and memories with ${pendingDelete.characterName}.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::confirmDeleteConversation,
                    enabled = !uiState.isDeletingConversation,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text(if (uiState.isDeletingConversation) "Deleting..." else "Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissDeleteConversation,
                    enabled = !uiState.isDeletingConversation,
                ) {
                    Text("Cancel")
                }
            },
        )
    }

    if (uiState.isMyNoteComposerOpen) {
        MyNoteComposerSheet(
            existingNote = if (uiState.isReplacingMyNote) uiState.myNote else null,
            isSubmitting = uiState.isSubmittingMyNote,
            errorMessage = uiState.myNoteError,
            onPost = viewModel::postMyNote,
            onDismiss = viewModel::dismissMyNoteSheets,
        )
    }

    val liveMyNote = uiState.myNote
    if (uiState.isMyNoteViewerOpen && liveMyNote != null) {
        MyNoteViewerSheet(
            note = liveMyNote,
            isSubmitting = uiState.isSubmittingMyNote,
            errorMessage = uiState.myNoteError,
            onReplace = viewModel::openReplaceMyNote,
            onDelete = viewModel::deleteMyNote,
            onDismiss = viewModel::dismissMyNoteSheets,
        )
    }

    val selectedNote = uiState.selectedCharacterNote
    if (selectedNote != null) {
        CharacterNoteSheet(
            note = selectedNote,
            isSubmitting = uiState.isReplyingToNote,
            errorMessage = uiState.characterNoteError,
            onReplyInChat = { quickReply ->
                viewModel.replyToCharacterNote(
                    note = selectedNote,
                    quickReply = quickReply,
                    onOpenChat = onOpenChat,
                )
            },
            onDismiss = viewModel::dismissCharacterNote,
        )
    }

    if (uiState.characterPicker.isOpen) {
        CharacterPickerSheet(
            state = uiState.characterPicker,
            onRetryCharacters = viewModel::reloadCharactersForPicker,
            onSelectCharacter = { character ->
                viewModel.selectCharacterForNewChat(
                    character = character,
                    onOpenChat = onOpenChat,
                )
            },
            onSelectScenario = { character, scenario ->
                viewModel.startConversationWithScenario(
                    character = character,
                    scenario = scenario,
                    onOpenChat = onOpenChat,
                )
            },
            onRetryScenarios = { character ->
                viewModel.selectCharacterForNewChat(
                    character = character,
                    onOpenChat = onOpenChat,
                )
            },
            onBackToCharacters = viewModel::backToCharacterList,
            onDismiss = viewModel::dismissCharacterPicker,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatsContent(
    state: ChatsUiState,
    onOpenChat: (characterId: String, sessionId: String?, noteQuote: String?) -> Unit,
    onOpenAccount: () -> Unit,
    onRefreshAll: () -> Unit,
    onClearError: () -> Unit,
    onNewChatClick: () -> Unit,
    onMyNoteClick: () -> Unit,
    onCharacterNoteClick: (CharacterNote) -> Unit,
    onRequestDeleteConversation: (ConversationSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Chats",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                },
                actions = {
                    IconButton(onClick = onNewChatClick) {
                        Icon(
                            imageVector = Icons.Rounded.AddComment,
                            contentDescription = "New chat",
                        )
                    }
                    IconButton(onClick = onOpenAccount) {
                        CharacterAvatar(
                            displayName = state.currentUser?.displayName
                                ?: state.currentUser?.email
                                ?: "Account",
                            portraitAsset = state.currentUser?.avatarUrl,
                            size = 32.dp,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = state.isLoadingConversations,
            onRefresh = onRefreshAll,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "notes-row") {
                    NotesRow(
                        myNote = state.myNote,
                        characterNotes = state.characterNotes,
                        userDisplayName = state.currentUser?.displayName ?: state.currentUser?.email,
                        userAvatarUrl = state.currentUser?.avatarUrl,
                        onMyNoteClick = onMyNoteClick,
                        onCharacterNoteClick = onCharacterNoteClick,
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }

                if (state.errorBanner != null) {
                    item(key = "error-banner") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = state.errorBanner,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = onClearError) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Dismiss error",
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                when {
                    state.conversations.isEmpty() && state.isLoadingConversations -> {
                        item(key = "loading-conversations") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 64.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }

                    state.conversations.isEmpty() -> {
                        item(key = "empty-conversations") {
                            EmptyChatsState(onStartConversation = onNewChatClick)
                        }
                    }

                    else -> {
                        items(
                            items = state.conversations,
                            key = { it.sessionId },
                        ) { conversation ->
                            ConversationRow(
                                conversation = conversation,
                                onClick = {
                                    onOpenChat(
                                        conversation.characterId,
                                        conversation.sessionId,
                                        null,
                                    )
                                },
                                onRequestDelete = onRequestDeleteConversation,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyChatsState(
    onStartConversation: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(64.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.ChatBubbleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp),
                )
            }
        }

        Text(
            text = "No conversations yet",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )

        Text(
            text = "Start a conversation with a character to unlock their live notes and build shared memories.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            onClick = onStartConversation,
            shape = RoundedCornerShape(14.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.AddComment,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Start a conversation")
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun ChatsScreenPreview() {
    val now = Instant.parse("2026-12-03T12:00:00Z")
    MaterialTheme {
        ChatsContent(
            state = ChatsUiState(
                currentUser = UserProfile(id = "u1", displayName = "Alex Morgan"),
                myNote = UserNote(
                    id = "un1",
                    body = "late night coffee",
                    postedAt = now,
                    expiresAt = now + 24.hours,
                ),
                characterNotes = listOf(
                    CharacterNote(
                        id = "cn1",
                        characterId = "c1",
                        characterSlug = "edward",
                        characterName = "Edward",
                        kind = NoteKind.TEXT,
                        body = "still awake",
                        postedAt = now,
                        tone = NoteTone.MUNDANE,
                    ),
                ),
                conversations = listOf(
                    ConversationSummary(
                        sessionId = "s1",
                        characterId = "c1",
                        characterSlug = "edward",
                        characterName = "Edward",
                        storyTitle = "Fullmetal Alchemist",
                        lastMessage = "you always check the ledgers twice",
                        lastMessageAt = now,
                        unreadCount = 1,
                    ),
                ),
                isConversationsDirty = false,
            ),
            onOpenChat = { _, _, _ -> },
            onOpenAccount = {},
            onRefreshAll = {},
            onClearError = {},
            onNewChatClick = {},
            onMyNoteClick = {},
            onCharacterNoteClick = {},
            onRequestDeleteConversation = {},
        )
    }
}
