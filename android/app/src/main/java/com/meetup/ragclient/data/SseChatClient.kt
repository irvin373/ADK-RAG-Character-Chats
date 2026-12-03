package com.meetup.ragclient.data

import com.meetup.ragclient.domain.logic.ChatSseEvent
import com.meetup.ragclient.domain.logic.SseParser
import com.meetup.ragclient.domain.model.ChatError
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Payload sent to `POST /functions/v1/chat` matching `supabase/functions/chat/validate.ts`. */
@Serializable
data class ChatTurnRequest(
    @SerialName("session_id") val sessionId: String,
    val message: String,
    @SerialName("client_turn_id") val clientTurnId: String,
    val opening: Boolean = false,
    @SerialName("note_quote") val noteQuote: String = "",
    @SerialName("attachment_path") val attachmentPath: String? = null,
    @SerialName("attachment_width") val attachmentWidth: Int? = null,
    @SerialName("attachment_height") val attachmentHeight: Int? = null,
)

/** Streaming emission from [SseChatClient]. */
sealed interface SseStreamItem {
    data class Event(val event: ChatSseEvent) : SseStreamItem
    data class Failure(val error: ChatError) : SseStreamItem
}

/**
 * Direct OkHttp SSE client for `POST /functions/v1/chat` (bypasses `functions.invoke`
 * because `functions.invoke` buffers the full response instead of streaming).
 */
class SseChatClient(
    private val baseUrl: String,
    private val anonKey: String,
    okHttpClient: OkHttpClient,
    private val json: Json = SseParser.defaultJson,
) {
    private val streamingClient: OkHttpClient = okHttpClient.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    fun streamTurn(
        accessToken: String,
        payload: ChatTurnRequest,
    ): Flow<SseStreamItem> = flow {
        val url = "${baseUrl.trimEnd('/')}/functions/v1/chat"
        val bodyJson = json.encodeToString(payload)
        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Authorization", "Bearer $accessToken")
            .header("apikey", anonKey)
            .header("Accept", "text/event-stream")
            .build()

        val call = streamingClient.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string()
                    emit(SseStreamItem.Failure(mapHttpEdgeError(response.code, errorBody, json)))
                    return@flow
                }

                val body = response.body
                if (body == null) {
                    emit(SseStreamItem.Failure(ChatError.NetworkError("Empty streaming response body")))
                    return@flow
                }

                val parser = SseParser(json)
                var sawTerminalEvent = false
                val buffer = CharArray(4096)

                InputStreamReader(body.byteStream(), Charsets.UTF_8).use { reader ->
                    while (true) {
                        val read = reader.read(buffer)
                        if (read == -1) break
                        if (read > 0) {
                            val events = parser.feed(String(buffer, 0, read))
                            for (event in events) {
                                if (event is ChatSseEvent.TurnCompleted || event is ChatSseEvent.TurnError) {
                                    sawTerminalEvent = true
                                }
                                emit(SseStreamItem.Event(event))
                            }
                        }
                    }
                }

                val trailing = parser.finish()
                for (event in trailing) {
                    if (event is ChatSseEvent.TurnCompleted || event is ChatSseEvent.TurnError) {
                        sawTerminalEvent = true
                    }
                    emit(SseStreamItem.Event(event))
                }

                if (!sawTerminalEvent) {
                    emit(SseStreamItem.Failure(ChatError.NetworkError("Stream closed before turn_completed")))
                }
            }
        } catch (e: IOException) {
            emit(SseStreamItem.Failure(ChatError.NetworkError(e.message ?: "Stream interrupted")))
        }
    }.flowOn(Dispatchers.IO)
}
