package com.meetup.ragclient.ui.chat

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meetup.ragclient.data.toDisplayMessage
import com.meetup.ragclient.domain.logic.ChatRow
import com.meetup.ragclient.domain.model.ChatCharacter
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import com.meetup.ragclient.ui.haptics.rememberChatHaptics
import com.meetup.ragclient.ui.theme.ChatTheme
import kotlinx.datetime.Instant

/**
 * Primary chat conversation screen wired to [ChatViewModel].
 * Handles V4 lifecycle resume refreshes, tick-per-word streaming haptics,
 * V1/AC9 retry banners, AC8 image uploads, V13 keyboard insets, and AC12b reply reporting.
 */
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val chatHaptics = rememberChatHaptics()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onResume()
    }

    LaunchedEffect(uiState.isStreaming, uiState.streamingRawText) {
        if (!uiState.isStreaming) {
            chatHaptics.reset()
        } else if (uiState.streamingRawText.isNotEmpty()) {
            chatHaptics.onStreamingText(uiState.streamingRawText)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.snackbarMessages.collect { message ->
            chatHaptics.tickConfirm()
            snackbarHostState.showSnackbar(message)
        }
    }

    ChatScreenContent(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onToggleTheme = viewModel::toggleTheme,
        onInputTextChanged = viewModel::onInputTextChanged,
        onImagePicked = viewModel::onImageSelected,
        onClearPendingImage = viewModel::clearPendingImage,
        onClearPendingNoteQuote = viewModel::clearPendingNoteQuote,
        onSend = viewModel::sendMessage,
        onRetryFailedTurn = viewModel::retryFailedTurn,
        onDismissError = viewModel::dismissError,
        onResolveImageUrl = viewModel::resolveImageUrl,
        onRetryImageUrl = viewModel::retryImageUrl,
        onRequestReportMessage = viewModel::requestReportMessage,
        modifier = modifier,
    )

    val reportTarget = uiState.reportTargetMessage
    if (reportTarget != null) {
        ReportReplySheet(
            targetMessage = reportTarget,
            isSubmitting = uiState.isReporting,
            onDismiss = viewModel::dismissReportSheet,
            onSubmit = viewModel::submitReport,
        )
    }
}

/** Stateless chat screen content enabling isolated previews and UI verification. */
@Composable
fun ChatScreenContent(
    uiState: ChatUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onToggleTheme: () -> Unit,
    onInputTextChanged: (String) -> Unit,
    onImagePicked: (Uri) -> Unit,
    onClearPendingImage: () -> Unit,
    onClearPendingNoteQuote: () -> Unit,
    onSend: () -> Unit,
    onRetryFailedTurn: () -> Unit,
    onDismissError: () -> Unit,
    onResolveImageUrl: (String) -> Unit,
    onRetryImageUrl: (String) -> Unit,
    onRequestReportMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = ChatTheme.palette
    val characterName = uiState.character?.displayName ?: "Conversation"
    val showBanner = uiState.errorBanner != null || uiState.failedTurn != null
    val bannerMessage = uiState.errorBanner
        ?: uiState.failedTurn?.error?.toDisplayMessage()
        ?: ""
    val showRetryAction = uiState.failedTurn != null &&
        uiState.failedTurn.error !is ChatError.DailyLimitReached &&
        !uiState.isStreaming

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            ChatHeader(
                characterName = characterName,
                moodLabel = uiState.moodLabel,
                moodDotColorHex = uiState.moodDotColorHex,
                isDarkTheme = uiState.isDarkTheme,
                onBack = onBack,
                onToggleTheme = onToggleTheme,
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                AnimatedVisibility(visible = showBanner && bannerMessage.isNotBlank()) {
                    ChatErrorBanner(
                        message = bannerMessage,
                        showRetry = showRetryAction,
                        onRetry = onRetryFailedTurn,
                        onDismiss = onDismissError,
                    )
                }

                val pendingQuote = uiState.pendingNoteQuote
                AnimatedVisibility(visible = !pendingQuote.isNullOrBlank()) {
                    if (!pendingQuote.isNullOrBlank()) {
                        NoteQuoteBanner(
                            quote = pendingQuote,
                            onDismiss = onClearPendingNoteQuote,
                        )
                    }
                }

                ChatComposer(
                    characterName = uiState.character?.displayName,
                    inputText = uiState.inputText,
                    maxInputChars = uiState.maxInputChars,
                    pendingImage = uiState.pendingImage,
                    pendingImageUri = uiState.pendingImageUri,
                    isUploadingImage = uiState.isUploadingImage,
                    isStreaming = uiState.isStreaming,
                    isSessionReady = uiState.sessionId != null && !uiState.isInitializingSession,
                    onInputTextChanged = onInputTextChanged,
                    onImagePicked = onImagePicked,
                    onClearPendingImage = onClearPendingImage,
                    onSend = onSend,
                )
            }
        },
    ) { innerPadding ->
        ChatMessageList(
            rows = uiState.rows,
            streamingSegments = uiState.streamingSegments,
            streamingRawText = uiState.streamingRawText,
            isStreaming = uiState.isStreaming,
            isLoaded = uiState.isLoaded,
            isInitializingSession = uiState.isInitializingSession,
            signedImageUrls = uiState.signedImageUrls,
            failedImagePaths = uiState.failedImagePaths,
            onResolveImageUrl = onResolveImageUrl,
            onRetryImageUrl = onRetryImageUrl,
            onRequestReportMessage = onRequestReportMessage,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@Composable
private fun ChatErrorBanner(
    message: String,
    showRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = ChatTheme.palette
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = palette.errorBackground,
        border = BorderStroke(1.dp, palette.errorBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = palette.errorText,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = palette.errorText,
                modifier = Modifier.weight(1f),
            )
            if (showRetry) {
                TextButton(
                    onClick = onRetry,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = palette.errorText),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Retry", style = MaterialTheme.typography.labelMedium)
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss error",
                    tint = palette.errorText,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

private fun samplePreviewUiState(isDark: Boolean): ChatUiState {
    val t1 = Instant.parse("2026-12-03T15:00:00Z")
    val t2 = Instant.parse("2026-12-03T15:02:00Z")
    return ChatUiState(
        sessionId = "preview-session",
        character = ChatCharacter(
            id = "edward-id",
            storyId = 1L,
            slug = "edward",
            displayName = "Edward",
            active = true,
        ),
        moodSlug = "warm",
        moodLabel = "Feeling warm",
        moodDotColorHex = "#34C759",
        isLoaded = true,
        canAutoSend = true,
        isStreaming = true,
        streamingSegments = emptyList(),
        pendingNoteQuote = "midnight tea on the east terrace",
        isDarkTheme = isDark,
        rows = listOf(
            ChatRow.DayStamp("day:2026-12-03", "Today", t1),
            ChatRow.NarrationLine(
                rowKey = "m1:seg:0",
                messageKey = "m1",
                serverId = "srv-1",
                isPending = false,
                text = "He looks up from the ledger, pen resting lightly between his fingers.",
            ),
            ChatRow.MessageBubble(
                rowKey = "m1:seg:1",
                messageKey = "m1",
                serverId = "srv-1",
                isPending = false,
                role = MessageRole.ASSISTANT,
                text = "you're up early. trouble sleeping or did the rain wake you?",
                isFirstInGroup = true,
                isLastInGroup = true,
                createdAt = t1,
            ),
            ChatRow.NoteQuote(
                rowKey = "m2:note",
                messageKey = "m2",
                quote = "someone forgot the east wing keys again",
                isFromUser = true,
            ),
            ChatRow.MessageBubble(
                rowKey = "m2:seg:0",
                messageKey = "m2",
                serverId = "srv-2",
                isPending = false,
                role = MessageRole.USER,
                text = "couldn't sleep after reading your note",
                isFirstInGroup = true,
                isLastInGroup = true,
                createdAt = t2,
            ),
            ChatRow.SeenMark("m2:seen", "m2"),
            ChatRow.EmojiBubble(
                rowKey = "m3:seg:0",
                messageKey = "m3",
                serverId = "srv-3",
                isPending = false,
                role = MessageRole.ASSISTANT,
                text = "😏",
                createdAt = t2,
            ),
        ),
    )
}

@Preview(name = "Chat Screen Dark", showBackground = true)
@Composable
private fun ChatScreenDarkPreview() {
    ChatTheme(darkTheme = true) {
        ChatScreenContent(
            uiState = samplePreviewUiState(isDark = true),
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onToggleTheme = {},
            onInputTextChanged = {},
            onImagePicked = {},
            onClearPendingImage = {},
            onClearPendingNoteQuote = {},
            onSend = {},
            onRetryFailedTurn = {},
            onDismissError = {},
            onResolveImageUrl = {},
            onRetryImageUrl = {},
            onRequestReportMessage = {},
        )
    }
}

@Preview(name = "Chat Screen Light", showBackground = true)
@Composable
private fun ChatScreenLightPreview() {
    ChatTheme(darkTheme = false) {
        ChatScreenContent(
            uiState = samplePreviewUiState(isDark = false).copy(
                isStreaming = true,
                streamingSegments = listOf(
                    MessageSegment(SegmentType.DIALOGUE, "stay a minute. i just put the kettle on"),
                ),
                streamingRawText = "stay a minute. i just put the kettle on",
            ),
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onToggleTheme = {},
            onInputTextChanged = {},
            onImagePicked = {},
            onClearPendingImage = {},
            onClearPendingNoteQuote = {},
            onSend = {},
            onRetryFailedTurn = {},
            onDismissError = {},
            onResolveImageUrl = {},
            onRetryImageUrl = {},
            onRequestReportMessage = {},
        )
    }
}
