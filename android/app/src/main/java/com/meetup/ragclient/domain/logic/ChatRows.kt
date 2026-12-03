package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.ChatMessage
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Renderable row in a chat thread `LazyColumn`. Every row carries a stable
 * [rowKey] derived from `message.key` + segment index (never `serverId` alone,
 * preserving item identity across optimistic -> confirmed updates per V2).
 */
sealed interface ChatRow {
    val rowKey: String

    data class DayStamp(
        override val rowKey: String,
        val label: String,
        val timestamp: Instant,
    ) : ChatRow

    data class NoteQuote(
        override val rowKey: String,
        val messageKey: String,
        val quote: String,
        val isFromUser: Boolean,
    ) : ChatRow

    data class ImageBubble(
        override val rowKey: String,
        val messageKey: String,
        val serverId: String?,
        val isPending: Boolean,
        val role: MessageRole,
        val attachmentPath: String,
        val width: Int?,
        val height: Int?,
        val createdAt: Instant,
    ) : ChatRow

    data class MessageBubble(
        override val rowKey: String,
        val messageKey: String,
        val serverId: String?,
        val isPending: Boolean,
        val role: MessageRole,
        val text: String,
        val isFirstInGroup: Boolean = true,
        val isLastInGroup: Boolean = true,
        val createdAt: Instant,
    ) : ChatRow

    data class NarrationLine(
        override val rowKey: String,
        val messageKey: String,
        val serverId: String?,
        val isPending: Boolean,
        val text: String,
    ) : ChatRow

    data class EmojiBubble(
        override val rowKey: String,
        val messageKey: String,
        val serverId: String?,
        val isPending: Boolean,
        val role: MessageRole,
        val text: String,
        val createdAt: Instant,
    ) : ChatRow

    data class SeenMark(
        override val rowKey: String,
        val messageKey: String,
    ) : ChatRow
}

private fun ChatMessage.resolvedSegments(): List<MessageSegment> {
    if (segments.isNotEmpty()) return segments
    if (rawText.isBlank()) return emptyList()
    return if (role == MessageRole.USER) {
        listOf(MessageSegment(type = SegmentType.DIALOGUE, text = rawText.trim()))
    } else {
        parseSegments(extractMood(rawText).text)
    }
}

/**
 * Transforms [messages] into keyed [ChatRow] items with day stamps, note-reply
 * quotes, image attachments, narration lines, emoji-only bubbles, dialogue bubbles,
 * and a [ChatRow.SeenMark] directly after the last confirmed user message when
 * an assistant reply follows it or the thread has been read past its timestamp.
 */
fun buildChatRows(
    messages: List<ChatMessage>,
    lastReadAt: Instant? = null,
    now: Instant = Clock.System.now(),
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
): List<ChatRow> {
    if (messages.isEmpty()) return emptyList()

    val lastConfirmedUserIndex = messages.indexOfLast { it.role == MessageRole.USER && !it.isPending }
    val shouldShowSeen = if (lastConfirmedUserIndex >= 0) {
        val userMsg = messages[lastConfirmedUserIndex]
        val assistantRepliedAfter = messages
            .drop(lastConfirmedUserIndex + 1)
            .any { it.role == MessageRole.ASSISTANT }
        val threadReadPastUser = lastReadAt != null && lastReadAt >= userMsg.createdAt
        assistantRepliedAfter || threadReadPastUser
    } else {
        false
    }

    val rawRows = mutableListOf<ChatRow>()
    var previousDate: LocalDate? = null

    messages.forEachIndexed { msgIndex, message ->
        val messageDate = message.createdAt.toLocalDateTime(timeZone).date
        if (previousDate != messageDate) {
            rawRows.add(
                ChatRow.DayStamp(
                    rowKey = "day:$messageDate",
                    label = formatThreadDayStamp(message.createdAt, now = now, timeZone = timeZone),
                    timestamp = message.createdAt,
                ),
            )
            previousDate = messageDate
        }

        val quote = message.noteQuote?.trim()?.takeIf { it.isNotEmpty() }
        if (quote != null) {
            rawRows.add(
                ChatRow.NoteQuote(
                    rowKey = "${message.key}:note",
                    messageKey = message.key,
                    quote = quote,
                    isFromUser = message.role == MessageRole.USER,
                ),
            )
        }

        val attachment = message.attachmentPath?.trim()?.takeIf { it.isNotEmpty() }
        if (attachment != null) {
            rawRows.add(
                ChatRow.ImageBubble(
                    rowKey = "${message.key}:image",
                    messageKey = message.key,
                    serverId = message.serverId,
                    isPending = message.isPending,
                    role = message.role,
                    attachmentPath = attachment,
                    width = message.attachmentWidth,
                    height = message.attachmentHeight,
                    createdAt = message.createdAt,
                ),
            )
        }

        message.resolvedSegments().forEachIndexed { segIndex, segment ->
            val segKey = "${message.key}:seg:$segIndex"
            when (segment.type) {
                SegmentType.NARRATION -> rawRows.add(
                    ChatRow.NarrationLine(
                        rowKey = segKey,
                        messageKey = message.key,
                        serverId = message.serverId,
                        isPending = message.isPending,
                        text = segment.text,
                    ),
                )

                SegmentType.DIALOGUE -> if (isEmojiOnlyMessage(segment.text)) {
                    rawRows.add(
                        ChatRow.EmojiBubble(
                            rowKey = segKey,
                            messageKey = message.key,
                            serverId = message.serverId,
                            isPending = message.isPending,
                            role = message.role,
                            text = segment.text.trim(),
                            createdAt = message.createdAt,
                        ),
                    )
                } else {
                    rawRows.add(
                        ChatRow.MessageBubble(
                            rowKey = segKey,
                            messageKey = message.key,
                            serverId = message.serverId,
                            isPending = message.isPending,
                            role = message.role,
                            text = segment.text,
                            createdAt = message.createdAt,
                        ),
                    )
                }
            }
        }

        if (shouldShowSeen && msgIndex == lastConfirmedUserIndex) {
            rawRows.add(
                ChatRow.SeenMark(
                    rowKey = "${message.key}:seen",
                    messageKey = message.key,
                ),
            )
        }
    }

    // Compute bubble grouping metadata across adjacent MessageBubbles of the same role.
    return rawRows.mapIndexed { index, row ->
        if (row !is ChatRow.MessageBubble) {
            row
        } else {
            val prev = rawRows.getOrNull(index - 1) as? ChatRow.MessageBubble
            val next = rawRows.getOrNull(index + 1) as? ChatRow.MessageBubble
            row.copy(
                isFirstInGroup = prev == null || prev.role != row.role,
                isLastInGroup = next == null || next.role != row.role,
            )
        }
    }
}
