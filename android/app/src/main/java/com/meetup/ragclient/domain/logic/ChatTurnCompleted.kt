package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.ChatMessage
import com.meetup.ragclient.domain.model.MessageRole
import com.meetup.ragclient.domain.model.MessageSegment
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant

/**
 * Pure turn-completion merge (V5):
 * 1. Keeps the optimistic user message's stable [ChatMessage.key] when confirming it.
 * 2. Re-adds [optimisticUserMessage] if an interleaved background refetch dropped it.
 * 3. Appends the assistant message carrying [assistantMessageId] and parsed segments.
 * 4. Remains idempotent on SSE replay when [assistantMessageId] is already present.
 */
fun withCompletedTurn(
    messages: List<ChatMessage>,
    optimisticUserMessage: ChatMessage?,
    assistantMessageId: String,
    assistantSegments: List<MessageSegment>,
    assistantRawText: String = "",
    confirmedUserServerId: String? = null,
    completedAt: Instant = Clock.System.now(),
): List<ChatMessage> {
    val updated = messages.toMutableList()

    if (optimisticUserMessage != null) {
        val existingUserIdx = updated.indexOfFirst { existing ->
            existing.key == optimisticUserMessage.key ||
                (confirmedUserServerId != null && existing.serverId == confirmedUserServerId)
        }
        if (existingUserIdx >= 0) {
            val existing = updated[existingUserIdx]
            updated[existingUserIdx] = existing.copy(
                key = optimisticUserMessage.key,
                serverId = confirmedUserServerId ?: existing.serverId,
                isPending = false,
            )
        } else {
            val confirmedUser = optimisticUserMessage.copy(
                serverId = confirmedUserServerId ?: optimisticUserMessage.serverId,
                isPending = false,
            )
            // Place before the target assistant reply if the assistant reply already arrived on replay.
            val existingAssistantIdx = updated.indexOfFirst {
                it.serverId == assistantMessageId || (it.role == MessageRole.ASSISTANT && it.key == assistantMessageId)
            }
            if (existingAssistantIdx >= 0) {
                updated.add(existingAssistantIdx, confirmedUser)
            } else {
                updated.add(confirmedUser)
            }
        }
    }

    val cleanedText = extractMood(assistantRawText).text
    val resolvedSegments = when {
        assistantSegments.isNotEmpty() -> assistantSegments
        cleanedText.isNotEmpty() -> parseSegments(cleanedText)
        else -> emptyList()
    }
    val resolvedRawText = cleanedText.ifBlank {
        resolvedSegments.joinToString("\n") { it.text }
    }

    val existingAssistantIdx = updated.indexOfFirst {
        it.serverId == assistantMessageId || (it.role == MessageRole.ASSISTANT && it.key == assistantMessageId)
    }
    if (existingAssistantIdx >= 0) {
        val existing = updated[existingAssistantIdx]
        updated[existingAssistantIdx] = existing.copy(
            serverId = assistantMessageId,
            isPending = false,
            segments = if (resolvedSegments.isNotEmpty()) resolvedSegments else existing.segments,
            rawText = resolvedRawText.ifBlank { existing.rawText },
        )
    } else {
        updated.add(
            ChatMessage(
                key = assistantMessageId,
                serverId = assistantMessageId,
                isPending = false,
                role = MessageRole.ASSISTANT,
                segments = resolvedSegments,
                rawText = resolvedRawText,
                createdAt = completedAt,
            ),
        )
    }

    return updated
}
