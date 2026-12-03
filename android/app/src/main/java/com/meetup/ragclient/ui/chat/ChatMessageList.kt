package com.meetup.ragclient.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.meetup.ragclient.domain.logic.ChatRow
import com.meetup.ragclient.domain.logic.isEmojiOnlyMessage
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import com.meetup.ragclient.ui.theme.ChatTheme

/**
 * Scrollable chat timeline using stable [ChatRow.rowKey] item identities (V2)
 * and rendering live streaming segments / typing indicator below persisted rows.
 */
@Composable
fun ChatMessageList(
    rows: List<ChatRow>,
    streamingSegments: List<MessageSegment>,
    streamingRawText: String,
    isStreaming: Boolean,
    isLoaded: Boolean,
    isInitializingSession: Boolean,
    signedImageUrls: Map<String, String>,
    failedImagePaths: Set<String>,
    onResolveImageUrl: (String) -> Unit,
    onRetryImageUrl: (String) -> Unit,
    onRequestReportMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val palette = ChatTheme.palette
    val showTypingIndicator = isStreaming && streamingSegments.isEmpty() && streamingRawText.isBlank()
    val totalItemCount = rows.size + when {
        showTypingIndicator -> 1
        isStreaming && streamingSegments.isNotEmpty() -> streamingSegments.size
        else -> 0
    }

    var hasPerformedInitialScroll by remember { mutableStateOf(false) }
    val tailKey = rows.lastOrNull()?.rowKey

    LaunchedEffect(totalItemCount, tailKey, streamingRawText.length) {
        if (totalItemCount <= 0) return@LaunchedEffect
        val targetIndex = totalItemCount - 1
        if (!hasPerformedInitialScroll) {
            listState.scrollToItem(targetIndex)
            hasPerformedInitialScroll = true
        } else {
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val nearBottom = lastVisible >= (totalItemCount - 4).coerceAtLeast(0)
            if (nearBottom) {
                listState.animateScrollToItem(targetIndex)
            }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
    ) {
        if (!isLoaded && rows.isEmpty() && !isStreaming) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.5.dp,
                    color = palette.accent,
                )
                Text(
                    text = if (isInitializingSession) "Starting conversation…" else "Loading conversation…",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                // V2: key strictly on ChatRow.rowKey (derived from stable message.key + index).
                items(
                    items = rows,
                    key = { it.rowKey },
                    contentType = { it::class },
                ) { row ->
                    when (row) {
                        is ChatRow.DayStamp -> {
                            DayStampRow(
                                label = row.label,
                                modifier = Modifier.animateItem(),
                            )
                        }

                        is ChatRow.NoteQuote -> {
                            ThreadNoteQuote(
                                quote = row.quote,
                                isFromUser = row.isFromUser,
                                modifier = Modifier.animateItem(),
                            )
                        }

                        is ChatRow.ImageBubble -> {
                            val signedUrl = signedImageUrls[row.attachmentPath]
                            val hasFailed = failedImagePaths.contains(row.attachmentPath)
                            LaunchedEffect(row.attachmentPath) {
                                if (signedUrl == null && !hasFailed) {
                                    onResolveImageUrl(row.attachmentPath)
                                }
                            }
                            val canReport = row.role == MessageRole.ASSISTANT &&
                                !row.isPending &&
                                !row.serverId.isNullOrBlank()
                            ImageBubble(
                                role = row.role,
                                signedUrl = signedUrl,
                                width = row.width,
                                height = row.height,
                                isPending = row.isPending,
                                hasFailed = hasFailed,
                                canReport = canReport,
                                onRetryUrl = { onRetryImageUrl(row.attachmentPath) },
                                onLongPress = { onRequestReportMessage(row.messageKey) },
                                modifier = Modifier.animateItem(),
                            )
                        }

                        is ChatRow.MessageBubble -> {
                            val canReport = row.role == MessageRole.ASSISTANT &&
                                !row.isPending &&
                                !row.serverId.isNullOrBlank()
                            MessageBubble(
                                text = row.text,
                                role = row.role,
                                isPending = row.isPending,
                                isFirstInGroup = row.isFirstInGroup,
                                isLastInGroup = row.isLastInGroup,
                                canReport = canReport,
                                onLongPress = { onRequestReportMessage(row.messageKey) },
                                modifier = Modifier.animateItem(),
                            )
                        }

                        is ChatRow.NarrationLine -> {
                            // V2: only confirmed messages (non-pending with serverId) may be reported.
                            val canReport = !row.isPending && !row.serverId.isNullOrBlank()
                            NarrationLine(
                                text = row.text,
                                canReport = canReport,
                                onLongPress = { onRequestReportMessage(row.messageKey) },
                                modifier = Modifier.animateItem(),
                            )
                        }

                        is ChatRow.EmojiBubble -> {
                            val canReport = row.role == MessageRole.ASSISTANT &&
                                !row.isPending &&
                                !row.serverId.isNullOrBlank()
                            EmojiBubble(
                                text = row.text,
                                role = row.role,
                                isPending = row.isPending,
                                canReport = canReport,
                                onLongPress = { onRequestReportMessage(row.messageKey) },
                                modifier = Modifier.animateItem(),
                            )
                        }

                        is ChatRow.SeenMark -> {
                            SeenMarkRow(modifier = Modifier.animateItem())
                        }
                    }
                }

                if (showTypingIndicator) {
                    item(key = "streaming:typing", contentType = "typing") {
                        TypingIndicator(modifier = Modifier.animateItem())
                    }
                } else if (isStreaming && streamingSegments.isNotEmpty()) {
                    streamingSegments.forEachIndexed { index, segment ->
                        item(
                            key = "streaming:seg:$index",
                            contentType = segment.type,
                        ) {
                            when (segment.type) {
                                SegmentType.NARRATION -> NarrationLine(
                                    text = segment.text,
                                    canReport = false,
                                    onLongPress = {},
                                )

                                SegmentType.DIALOGUE -> if (isEmojiOnlyMessage(segment.text)) {
                                    EmojiBubble(
                                        text = segment.text.trim(),
                                        role = MessageRole.ASSISTANT,
                                        isPending = true,
                                        canReport = false,
                                        onLongPress = {},
                                    )
                                } else {
                                    val prevIsDialogue = streamingSegments.getOrNull(index - 1)
                                        ?.let { it.type == SegmentType.DIALOGUE && !isEmojiOnlyMessage(it.text) }
                                        ?: false
                                    val nextIsDialogue = streamingSegments.getOrNull(index + 1)
                                        ?.let { it.type == SegmentType.DIALOGUE && !isEmojiOnlyMessage(it.text) }
                                        ?: false
                                    MessageBubble(
                                        text = segment.text,
                                        role = MessageRole.ASSISTANT,
                                        isPending = false,
                                        isFirstInGroup = !prevIsDialogue,
                                        isLastInGroup = !nextIsDialogue,
                                        canReport = false,
                                        onLongPress = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayStampRow(
    label: String,
    modifier: Modifier = Modifier,
) {
    val palette = ChatTheme.palette
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.dayStamp,
        )
    }
}

@Composable
private fun SeenMarkRow(
    modifier: Modifier = Modifier,
) {
    val palette = ChatTheme.palette
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 6.dp, end = 4.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Text(
            text = "Seen",
            style = MaterialTheme.typography.labelSmall,
            color = palette.seenMark,
        )
    }
}
