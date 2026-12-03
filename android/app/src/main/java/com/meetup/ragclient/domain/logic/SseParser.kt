package com.meetup.ragclient.domain.logic

import com.meetup.ragclient.domain.model.MessageSegment
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Events emitted by `POST /functions/v1/chat` (`supabase/functions/chat/sse.ts`). */
sealed interface ChatSseEvent {
    data class TurnStarted(val turnId: String) : ChatSseEvent
    data class SegmentDelta(val text: String) : ChatSseEvent
    data class Mood(val mood: String) : ChatSseEvent
    data class TurnCompleted(
        val messageId: String,
        val segments: List<MessageSegment>,
    ) : ChatSseEvent

    data class TurnError(
        val error: String,
        val detail: String? = null,
    ) : ChatSseEvent
}

@Serializable
private data class TurnStartedPayload(
    @SerialName("turn_id") val turnId: String,
)

@Serializable
private data class SegmentDeltaPayload(
    val text: String,
)

@Serializable
private data class MoodPayload(
    val mood: String,
)

@Serializable
private data class TurnCompletedPayload(
    @SerialName("message_id") val messageId: String,
    val segments: List<MessageSegment> = emptyList(),
)

@Serializable
private data class TurnErrorPayload(
    val error: String,
    val detail: String? = null,
)

/**
 * Incremental Server-Sent Events parser tolerant of arbitrary TCP/HTTP chunk splits,
 * `\r\n` vs `\n` line endings, comment lines, and removed billing fields
 * (`charged`, `balance`, `free_turn`).
 */
class SseParser(
    private val json: Json = defaultJson,
) {
    private val lineBuffer = StringBuilder()
    private var currentEvent: String? = null
    private val dataLines = mutableListOf<String>()
    private var pendingCarriageReturn = false

    /** Feeds the next raw UTF-8 text chunk and returns any fully dispatched events. */
    fun feed(chunk: String): List<ChatSseEvent> {
        if (chunk.isEmpty()) return emptyList()
        val emitted = mutableListOf<ChatSseEvent>()

        for (ch in chunk) {
            if (pendingCarriageReturn) {
                pendingCarriageReturn = false
                if (ch == '\n') {
                    continue
                }
            }
            when (ch) {
                '\r' -> {
                    pendingCarriageReturn = true
                    processLine(lineBuffer.toString(), emitted)
                    lineBuffer.clear()
                }
                '\n' -> {
                    processLine(lineBuffer.toString(), emitted)
                    lineBuffer.clear()
                }
                else -> lineBuffer.append(ch)
            }
        }
        return emitted
    }

    /** Flushes any trailing line/event if the stream terminated cleanly without a trailing newline. */
    fun finish(): List<ChatSseEvent> {
        val emitted = mutableListOf<ChatSseEvent>()
        if (lineBuffer.isNotEmpty()) {
            processLine(lineBuffer.toString(), emitted)
            lineBuffer.clear()
        }
        dispatch(emitted)
        return emitted
    }

    private fun processLine(line: String, out: MutableList<ChatSseEvent>) {
        if (line.isEmpty()) {
            dispatch(out)
            return
        }
        if (line.startsWith(':')) return

        val colonIdx = line.indexOf(':')
        val field: String
        val value: String
        if (colonIdx < 0) {
            field = line
            value = ""
        } else {
            field = line.substring(0, colonIdx)
            val afterColon = line.substring(colonIdx + 1)
            value = if (afterColon.startsWith(' ')) afterColon.substring(1) else afterColon
        }

        when (field) {
            "event" -> currentEvent = value
            "data" -> dataLines.add(value)
            else -> Unit
        }
    }

    private fun dispatch(out: MutableList<ChatSseEvent>) {
        val eventName = currentEvent
        if (dataLines.isEmpty()) {
            currentEvent = null
            return
        }
        val payloadText = dataLines.joinToString("\n")
        currentEvent = null
        dataLines.clear()

        val parsed = parseEvent(eventName ?: "message", payloadText)
        if (parsed != null) out.add(parsed)
    }

    private fun parseEvent(eventName: String, payloadText: String): ChatSseEvent? = runCatching {
        when (eventName) {
            "turn_started" -> {
                val p = json.decodeFromString<TurnStartedPayload>(payloadText)
                ChatSseEvent.TurnStarted(turnId = p.turnId)
            }
            "segment_delta" -> {
                val p = json.decodeFromString<SegmentDeltaPayload>(payloadText)
                ChatSseEvent.SegmentDelta(text = p.text)
            }
            "mood" -> {
                val p = json.decodeFromString<MoodPayload>(payloadText)
                val normalized = p.mood.trim().lowercase()
                if (normalized in MOODS) ChatSseEvent.Mood(mood = normalized) else null
            }
            "turn_completed" -> {
                val p = json.decodeFromString<TurnCompletedPayload>(payloadText)
                ChatSseEvent.TurnCompleted(messageId = p.messageId, segments = p.segments)
            }
            "turn_error" -> {
                val p = json.decodeFromString<TurnErrorPayload>(payloadText)
                ChatSseEvent.TurnError(error = p.error, detail = p.detail)
            }
            else -> null
        }
    }.getOrNull()

    companion object {
        val defaultJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
    }
}
