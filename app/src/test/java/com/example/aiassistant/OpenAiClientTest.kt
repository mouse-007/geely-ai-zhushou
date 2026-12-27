package com.example.aiassistant

import com.example.aiassistant.data.remote.ApiMessage
import com.example.aiassistant.data.remote.OpenAiClient
import com.example.aiassistant.data.remote.StreamEvent
import com.example.aiassistant.domain.model.ModelProfile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiClientTest {
    private lateinit var server: MockWebServer
    private val client = OpenAiClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun profile() = ModelProfile(
        id = "p1",
        name = "测试模型",
        baseUrl = server.url("/v1").toString().trimEnd('/'),
        apiKey = "sk-test-secret",
        modelId = "test-model",
    )

    private fun sse(vararg payloads: String): String = buildString {
        for (p in payloads) {
            append("data: ").append(p).append("\n\n")
        }
    }

    private fun collect(events: List<String>): List<StreamEvent> = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setChunkedBody(events.joinToString(""), 5),
        )
        withTimeout(10_000) {
            client.streamChat(profile(), listOf(ApiMessage("user", JsonPrimitive("你好")))).toList()
        }
    }

    @Test
    fun stream_chineseContentSplitAcrossHttpChunks() {
        val events = collect(
            listOf(
                sse("""{"choices":[{"delta":{"content":"你"}}]}"""),
                sse("""{"choices":[{"delta":{"content":"好"}}]}"""),
                sse("""{"choices":[{"delta":{},"finish_reason":"stop"}]}"""),
                "data: [DONE]\n\n",
            ),
        )
        val deltas = events.filterIsInstance<StreamEvent.Delta>()
        assertEquals("你好", deltas.joinToString("") { it.content })
        assertTrue(events.last() is StreamEvent.Completed)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer sk-test-secret", request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"stream\":true"))
        assertTrue(body.contains("\"model\":\"test-model\""))
        assertFalse("不应发送 stream_options", body.contains("stream_options"))
    }

    @Test
    fun stream_reasoningContentIsSeparated() {
        val events = collect(
            listOf(
                sse("""{"choices":[{"delta":{"reasoning_content":"先想一想"}}]}"""),
                sse("""{"choices":[{"delta":{"content":"答案是 42"}}]}"""),
                "data: [DONE]\n\n",
            ),
        )
        val deltas = events.filterIsInstance<StreamEvent.Delta>()
        assertEquals("先想一想", deltas.joinToString("") { it.reasoning })
        assertEquals("答案是 42", deltas.joinToString("") { it.content })
        assertTrue(events.last() is StreamEvent.Completed)
    }

    @Test
    fun stream_nonSseFullJsonFallback() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"content":"整段回答","reasoning_content":"思考"}}]}"""),
        )
        val events = runBlocking {
            withTimeout(10_000) {
                client.streamChat(profile(), listOf(ApiMessage("user", JsonPrimitive("hi")))).toList()
            }
        }
        val delta = events.filterIsInstance<StreamEvent.Delta>().single()
        assertEquals("整段回答", delta.content)
        assertEquals("思考", delta.reasoning)
        assertTrue(events.last() is StreamEvent.Completed)
    }

    @Test
    fun stream_inlineErrorPayloadFails() {
        val events = collect(
            listOf(
                sse("""{"error":{"message":"model not found","type":"invalid_request_error"}}"""),
            ),
        )
        val failed = events.filterIsInstance<StreamEvent.Failed>().single()
        assertTrue(failed.message.contains("model not found"))
        assertFalse(events.any { it is StreamEvent.Completed })
    }

    @Test
    fun stream_http401MapsToReadableError() {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error":{"message":"Incorrect API key provided","type":"invalid_request_error"}}"""),
        )
        val events = runBlocking {
            withTimeout(10_000) {
                client.streamChat(profile(), listOf(ApiMessage("user", JsonPrimitive("hi")))).toList()
            }
        }
        val failed = events.filterIsInstance<StreamEvent.Failed>().single()
        assertTrue(failed.message.contains("API Key 无效"))
        assertTrue(failed.message.contains("Incorrect API key"))
    }

    @Test
    fun stream_http429MapsToReadableError() {
        server.enqueue(
            MockResponse().setResponseCode(429).setBody("""{"error":{"message":"rate limit"}}"""),
        )
        val events = runBlocking {
            withTimeout(10_000) {
                client.streamChat(profile(), listOf(ApiMessage("user", JsonPrimitive("hi")))).toList()
            }
        }
        val failed = events.filterIsInstance<StreamEvent.Failed>().single()
        assertTrue(failed.message.contains("请求过于频繁"))
    }

    @Test
    fun stream_networkFailureIsReported() {
        val badProfile = profile().copy(baseUrl = "http://127.0.0.1:1/v1")
        val events = runBlocking {
            withTimeout(15_000) {
                client.streamChat(badProfile, listOf(ApiMessage("user", JsonPrimitive("hi")))).toList()
            }
        }
        val failed = events.filterIsInstance<StreamEvent.Failed>().single()
        assertTrue(failed.message.contains("无法连接") || failed.message.contains("网络错误"))
    }

    @Test
    fun testConnection_modelsEndpointSuccess() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"object":"list","data":[]}"""),
        )
        val result = runBlocking { client.testConnection(profile()) }
        assertTrue(result.message, result.success)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer sk-test-secret", request.getHeader("Authorization"))
    }

    @Test
    fun testConnection_fallsBackToMinimalChatWhenModelsMissing() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"not found"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":"pong"}}]}"""),
        )
        val result = runBlocking { client.testConnection(profile()) }
        assertTrue(result.message, result.success)
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals("/v1/models", first.path)
        assertEquals("POST", second.method)
        assertEquals("/v1/chat/completions", second.path)
        val body = second.body.readUtf8()
        assertTrue(body.contains("\"max_tokens\":8"))
        assertTrue(body.contains("\"stream\":false"))
    }

    @Test
    fun testConnection_unauthorizedDoesNotFallback() {
        server.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid key"}}"""),
        )
        val result = runBlocking { client.testConnection(profile()) }
        assertFalse(result.success)
        assertTrue(result.message.contains("API Key 无效"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun testConnection_invalidBaseUrlFailsLocally() {
        val result = runBlocking { client.testConnection(profile().copy(baseUrl = "http://example.com/v1")) }
        assertFalse(result.success)
        assertTrue(result.message.contains("HTTPS"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun defaultClient_sendsUserAgentButNoOpenCodeSessionHeader() {
        val events = collect(
            listOf(
                sse("""{"choices":[{"delta":{"content":"ok"}}]}"""),
                "data: [DONE]\n\n",
            ),
        )
        assertTrue(events.last() is StreamEvent.Completed)
        val request = server.takeRequest()
        assertNull("普通服务不应收到 x-opencode-session", request.getHeader("x-opencode-session"))
        assertEquals(OpenAiClient.USER_AGENT, request.getHeader("User-Agent"))
    }

    @Test
    fun openCodeGo_streamSendsStableSessionHeaderAndUserAgent() {
        val goClient = OpenAiClient(openCodeSessionHosts = setOf("localhost", "127.0.0.1"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    sse("""{"choices":[{"delta":{"content":"好"}}]}""") + "data: [DONE]\n\n",
                ),
        )
        val events = runBlocking {
            withTimeout(10_000) {
                goClient.streamChat(
                    profile(),
                    listOf(ApiMessage("user", JsonPrimitive("hi"))),
                    sessionId = "conv-abc123",
                ).toList()
            }
        }
        assertTrue(events.last() is StreamEvent.Completed)
        val request = server.takeRequest()
        assertEquals("conv-abc123", request.getHeader("x-opencode-session"))
        assertEquals(OpenAiClient.USER_AGENT, request.getHeader("User-Agent"))
    }

    @Test
    fun openCodeGo_withoutSessionId_stillSendsGeneratedHeader() {
        val goClient = OpenAiClient(openCodeSessionHosts = setOf("localhost", "127.0.0.1"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: [DONE]\n\n"),
        )
        runBlocking {
            withTimeout(10_000) {
                goClient.streamChat(profile(), listOf(ApiMessage("user", JsonPrimitive("hi")))).toList()
            }
        }
        val request = server.takeRequest()
        val header = request.getHeader("x-opencode-session")
        assertTrue(!header.isNullOrBlank())
    }

    @Test
    fun openCodeGo_testConnectionIncludesSessionHeaderOnBothRequests() {
        val goClient = OpenAiClient(openCodeSessionHosts = setOf("localhost", "127.0.0.1"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"message":"not found"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":"pong"}}]}"""),
        )
        val result = runBlocking { goClient.testConnection(profile()) }
        assertTrue(result.message, result.success)
        val modelsReq = server.takeRequest()
        val chatReq = server.takeRequest()
        assertEquals("probe-p1", modelsReq.getHeader("x-opencode-session"))
        assertEquals("probe-p1", chatReq.getHeader("x-opencode-session"))
        assertEquals(OpenAiClient.USER_AGENT, chatReq.getHeader("User-Agent"))
    }
}
