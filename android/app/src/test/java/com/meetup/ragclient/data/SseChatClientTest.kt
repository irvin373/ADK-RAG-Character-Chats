package com.meetup.ragclient.data

import com.meetup.ragclient.domain.logic.ChatSseEvent
import com.meetup.ragclient.domain.model.ChatError
import com.meetup.ragclient.domain.model.MessageSegment
import com.meetup.ragclient.domain.model.SegmentType
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SseChatClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: SseChatClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        client = SseChatClient(
            baseUrl = server.url("/").toString(),
            anonKey = "test-anon-key",
            okHttpClient = okHttp,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `posts to functions v1 chat with auth headers and streams SSE events`() = runTest {
        val sseBody = buildString {
            append("event: turn_started\ndata: {\"turn_id\":\"turn-uuid-1\"}\n\n")
            append("event: segment_delta\ndata: {\"text\":\"*He blinks.* \"}\n\n")
            append("event: segment_delta\ndata: {\"text\":\"what did u say\"}\n\n")
            append("event: mood\ndata: {\"mood\":\"curious\"}\n\n")
            append(
                "event: turn_completed\ndata: {\"message_id\":\"msg-uuid-1\"," +
                    "\"segments\":[{\"type\":\"narration\",\"text\":\"He blinks.\"}," +
                    "{\"type\":\"dialogue\",\"text\":\"what did u say\"}]}\n\n",
            )
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody),
        )

        val payload = ChatTurnRequest(
            sessionId = "22222222-2222-2222-2222-222222222222",
            message = "hello",
            clientTurnId = "client-turn-1",
            opening = false,
            noteQuote = "quiet tonight",
            attachmentPath = "u/s/a.jpg",
            attachmentWidth = 800,
            attachmentHeight = 600,
        )

        val items = client.streamTurn("user-jwt-123", payload).toList()

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/functions/v1/chat", recorded.path)
        assertEquals("Bearer user-jwt-123", recorded.getHeader("Authorization"))
        assertEquals("test-anon-key", recorded.getHeader("apikey"))

        val sentJson = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("22222222-2222-2222-2222-222222222222", sentJson["session_id"]?.jsonPrimitive?.content)
        assertEquals("hello", sentJson["message"]?.jsonPrimitive?.content)
        assertEquals("client-turn-1", sentJson["client_turn_id"]?.jsonPrimitive?.content)
        assertEquals("quiet tonight", sentJson["note_quote"]?.jsonPrimitive?.content)
        assertEquals("u/s/a.jpg", sentJson["attachment_path"]?.jsonPrimitive?.content)

        assertEquals(
            listOf(
                SseStreamItem.Event(ChatSseEvent.TurnStarted("turn-uuid-1")),
                SseStreamItem.Event(ChatSseEvent.SegmentDelta("*He blinks.* ")),
                SseStreamItem.Event(ChatSseEvent.SegmentDelta("what did u say")),
                SseStreamItem.Event(ChatSseEvent.Mood("curious")),
                SseStreamItem.Event(
                    ChatSseEvent.TurnCompleted(
                        messageId = "msg-uuid-1",
                        segments = listOf(
                            MessageSegment(SegmentType.NARRATION, "He blinks."),
                            MessageSegment(SegmentType.DIALOGUE, "what did u say"),
                        ),
                    ),
                ),
            ),
            items,
        )
    }

    @Test
    fun `maps 429 daily_chat_limit_reached and 400 403 404 edge errors`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"error":"daily_chat_limit_reached"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":"message_too_long"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("""{"error":"bad_attachment"}"""),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":"session_not_found"}"""),
        )

        val baseReq = ChatTurnRequest(
            sessionId = "22222222-2222-2222-2222-222222222222",
            message = "hi",
            clientTurnId = "t1",
        )

        assertEquals(
            listOf(SseStreamItem.Failure(ChatError.DailyLimitReached)),
            client.streamTurn("jwt", baseReq).toList(),
        )
        assertEquals(
            listOf(SseStreamItem.Failure(ChatError.MessageTooLong)),
            client.streamTurn("jwt", baseReq).toList(),
        )
        assertEquals(
            listOf(SseStreamItem.Failure(ChatError.BadAttachment)),
            client.streamTurn("jwt", baseReq).toList(),
        )
        assertEquals(
            listOf(SseStreamItem.Failure(ChatError.SessionNotFound)),
            client.streamTurn("jwt", baseReq).toList(),
        )
    }

    @Test
    fun `mid-stream drop emits NetworkError and retry reuses exact same client_turn_id`() = runTest {
        // First attempt drops before turn_completed.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("event: turn_started\ndata: {\"turn_id\":\"turn-1\"}\n\nevent: segment_delta\ndata: {\"text\":\"half\"}\n\n")
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END),
        )
        // Second attempt (retry) completes with replay.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "event: turn_started\ndata: {\"turn_id\":\"turn-1\"}\n\n" +
                        "event: turn_completed\ndata: {\"message_id\":\"msg-1\",\"segments\":[{\"type\":\"dialogue\",\"text\":\"complete\"}]}\n\n",
                ),
        )

        val req = ChatTurnRequest(
            sessionId = "22222222-2222-2222-2222-222222222222",
            message = "hello again",
            clientTurnId = "stable-turn-id-42",
        )

        val firstAttempt = client.streamTurn("jwt", req).toList()
        assertTrue(firstAttempt.last() is SseStreamItem.Failure)
        assertTrue((firstAttempt.last() as SseStreamItem.Failure).error is ChatError.NetworkError)

        val retryAttempt = client.streamTurn("jwt", req).toList()
        assertTrue(retryAttempt.last() is SseStreamItem.Event)
        assertEquals(
            ChatSseEvent.TurnCompleted(
                messageId = "msg-1",
                segments = listOf(MessageSegment(SegmentType.DIALOGUE, "complete")),
            ),
            (retryAttempt.last() as SseStreamItem.Event).event,
        )

        val req1Json = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val req2Json = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("stable-turn-id-42", req1Json["client_turn_id"]?.jsonPrimitive?.content)
        assertEquals("stable-turn-id-42", req2Json["client_turn_id"]?.jsonPrimitive?.content)
    }
}
