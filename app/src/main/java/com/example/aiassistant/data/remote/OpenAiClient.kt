package com.example.aiassistant.data.remote

import com.example.aiassistant.domain.model.ModelProfile
import com.example.aiassistant.util.ApiUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

sealed interface StreamEvent {
    data class Delta(val content: String, val reasoning: String) : StreamEvent
    data object Completed : StreamEvent
    data class Failed(val message: String) : StreamEvent
}

data class ConnectionTestResult(
    val success: Boolean,
    val message: String,
    val latencyMs: Long? = null,
)

@Serializable
internal data class ApiErrorBody(
    val message: String? = null,
    val type: String? = null,
    val code: JsonElement? = null,
)

@Serializable
internal data class ApiErrorEnvelope(val error: ApiErrorBody? = null)

@Serializable
internal data class ChatRequest(
    val model: String,
    val messages: List<ApiMessage>,
    val stream: Boolean,
    @SerialName("max_tokens") val maxTokens: Int? = null,
)

@Serializable
internal data class StreamDelta(
    val content: String? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
    val reasoning: String? = null,
)

@Serializable
internal data class ResponseMessage(
    val content: JsonElement? = null,
    @SerialName("reasoning_content") val reasoningContent: String? = null,
    val reasoning: String? = null,
)

@Serializable
internal data class StreamChoice(
    val delta: StreamDelta? = null,
    val message: ResponseMessage? = null,
    @SerialName("finish_reason") val finishReason: String? = null,
)

@Serializable
internal data class StreamChunk(
    val choices: List<StreamChoice> = emptyList(),
    val error: ApiErrorBody? = null,
)

class OpenAiClient(
    private val client: OkHttpClient = defaultClient(),
    /** 这些域名（及其子域名）的请求会附带 x-opencode-session；测试中可替换为 localhost。 */
    private val openCodeSessionHosts: Set<String> = setOf("opencode.ai"),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
        encodeDefaults = false
    }

    fun streamChat(
        profile: ModelProfile,
        messages: List<ApiMessage>,
        /** 每个会话保持稳定，OpenCode Go 用于路由与 prompt 缓存；其他服务会忽略它。 */
        sessionId: String? = null,
    ): Flow<StreamEvent> = callbackFlow {
        val url = ApiUrl.chatCompletions(profile.baseUrl)
        val requestJson = json.encodeToString(
            ChatRequest.serializer(),
            ChatRequest(model = profile.modelId.trim(), messages = messages, stream = true),
        )
        val request = Request.Builder()
            .url(url)
            .commonHeaders(profile, sessionId, accept = "text/event-stream")
            .post(requestJson.toRequestBody(JSON_MEDIA))
            .build()

        val call = client.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!call.isCanceled()) {
                    trySend(StreamEvent.Failed(networkError(e)))
                }
                close()
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    try {
                        if (!resp.isSuccessful) {
                            val body = resp.body?.string().orEmpty()
                            trySend(StreamEvent.Failed(httpError(resp.code, body)))
                            return
                        }
                        val body = resp.body
                        if (body == null) {
                            trySend(StreamEvent.Failed("服务端返回了空响应"))
                            return
                        }
                        val contentType = resp.header("Content-Type").orEmpty().lowercase()
                        if (contentType.contains("text/event-stream")) {
                            readSse(body.source(), call) { event -> trySend(event) }
                        } else {
                            val text = body.string()
                            handleNonSseBody(text, call) { event -> trySend(event) }
                        }
                    } catch (e: IOException) {
                        if (!call.isCanceled()) {
                            trySend(StreamEvent.Failed(networkError(e)))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!call.isCanceled()) {
                            trySend(StreamEvent.Failed("解析服务端响应失败：${e.message ?: e.javaClass.simpleName}"))
                        }
                    } finally {
                        close()
                    }
                }
            }
        })
        awaitClose { call.cancel() }
    }.buffer(Channel.UNLIMITED)

    private fun readSse(source: okio.BufferedSource, call: Call, emit: (StreamEvent) -> Unit) {
        val parser = SseParser()
        var failed = false
        var sawDelta = false
        var done = false

        fun process(payloads: List<String>) {
            for (payload in payloads) {
                if (done || failed) return
                if (payload.trim() == "[DONE]") {
                    done = true
                    return
                }
                when (val r = processPayload(payload)) {
                    is PayloadResult.Delta -> {
                        sawDelta = true
                        emit(StreamEvent.Delta(r.content, r.reasoning))
                    }
                    is PayloadResult.Error -> {
                        failed = true
                        emit(StreamEvent.Failed(r.message))
                    }
                    PayloadResult.Ignore -> Unit
                }
            }
        }

        while (!source.exhausted() && !done && !failed) {
            val line = source.readUtf8Line() ?: break
            process(parser.feed(line))
        }
        if (!done && !failed) {
            process(parser.finish())
        }
        if (!failed) {
            // 即使服务端没有 [DONE]，正常读到 EOF 也视为完成
            if (done || sawDelta || !call.isCanceled()) {
                emit(StreamEvent.Completed)
            }
        }
    }

    private fun handleNonSseBody(text: String, call: Call, emit: (StreamEvent) -> Unit) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            emit(StreamEvent.Failed("服务端返回了空内容"))
            return
        }
        // 有些服务会忽略 stream=true 直接返回完整 JSON
        val full = processPayload(trimmed)
        if (full is PayloadResult.Delta && (full.content.isNotEmpty() || full.reasoning.isNotEmpty())) {
            emit(StreamEvent.Delta(full.content, full.reasoning))
            emit(StreamEvent.Completed)
            return
        }
        if (full is PayloadResult.Error) {
            emit(StreamEvent.Failed(full.message))
            return
        }
        // 再尝试按 SSE 文本解析（例如 Content-Type 缺失的流式响应）
        if (trimmed.lineSequence().any { it.startsWith("data:") }) {
            val parser = SseParser()
            var sawDelta = false
            var failed = false
            var done = false

            fun handle(payloads: List<String>) {
                for (payload in payloads) {
                    if (failed || done) return
                    if (payload.trim() == "[DONE]") {
                        done = true
                        return
                    }
                    when (val r = processPayload(payload)) {
                        is PayloadResult.Delta -> {
                            sawDelta = true
                            emit(StreamEvent.Delta(r.content, r.reasoning))
                        }
                        is PayloadResult.Error -> {
                            failed = true
                            emit(StreamEvent.Failed(r.message))
                        }
                        PayloadResult.Ignore -> Unit
                    }
                }
            }

            for (line in trimmed.lineSequence()) {
                handle(parser.feed(line))
            }
            if (!failed && !done) handle(parser.finish())
            if (failed) return
            if (done || sawDelta) {
                emit(StreamEvent.Completed)
            } else {
                emit(StreamEvent.Failed("无法解析服务端响应：${trimmed.take(200)}"))
            }
            return
        }
        emit(StreamEvent.Failed("无法解析服务端响应：${trimmed.take(200)}"))
    }

    private sealed interface PayloadResult {
        data class Delta(val content: String, val reasoning: String) : PayloadResult
        data class Error(val message: String) : PayloadResult
        data object Ignore : PayloadResult
    }

    private fun processPayload(payload: String): PayloadResult {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) return PayloadResult.Ignore
        val chunk = try {
            json.decodeFromString(StreamChunk.serializer(), trimmed)
        } catch (_: Exception) {
            return PayloadResult.Error("无法解析服务端数据：${trimmed.take(160)}")
        }
        chunk.error?.let { err ->
            val msg = err.message?.takeIf { it.isNotBlank() } ?: "服务端返回错误"
            return PayloadResult.Error(msg)
        }
        val choice = chunk.choices.firstOrNull() ?: return PayloadResult.Ignore
        val deltaText = choice.delta?.content.orEmpty()
        val deltaReasoning = choice.delta?.reasoningContent ?: choice.delta?.reasoning ?: ""
        if (deltaText.isNotEmpty() || deltaReasoning.isNotEmpty()) {
            return PayloadResult.Delta(deltaText, deltaReasoning)
        }
        val message = choice.message ?: return PayloadResult.Ignore
        val fullText = extractText(message.content)
        val fullReasoning = message.reasoningContent ?: message.reasoning ?: ""
        if (fullText.isNotEmpty() || fullReasoning.isNotEmpty()) {
            return PayloadResult.Delta(fullText, fullReasoning)
        }
        return PayloadResult.Ignore
    }

    private fun extractText(el: JsonElement?): String = when (el) {
        null -> ""
        is JsonPrimitive -> el.contentOrNull.orEmpty()
        is JsonArray -> el.mapNotNull { part ->
            val obj = part as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            (obj["text"] as? JsonPrimitive)?.contentOrNull
        }.joinToString("")
        else -> ""
    }

    suspend fun testConnection(profile: ModelProfile): ConnectionTestResult = withContext(Dispatchers.IO) {
        ApiUrl.validate(profile.baseUrl)?.let { return@withContext ConnectionTestResult(false, it) }
        val started = System.currentTimeMillis()
        val tester = client.newBuilder()
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
        val sessionId = "probe-${profile.id.ifBlank { UUID.randomUUID().toString() }}"
        try {
            // 1. 优先 GET /models（不消耗 token）
            val modelsReq = Request.Builder()
                .url(ApiUrl.models(profile.baseUrl))
                .commonHeaders(profile, sessionId)
                .get()
                .build()
            val modelsResp = tester.newCall(modelsReq).execute()
            modelsResp.use { resp ->
                if (resp.isSuccessful) {
                    return@withContext ConnectionTestResult(true, "连接成功，接口可用", System.currentTimeMillis() - started)
                }
                val body = resp.body?.string().orEmpty()
                if (resp.code !in listOf(404, 405, 501)) {
                    return@withContext ConnectionTestResult(false, httpError(resp.code, body))
                }
            }
            // 2. 部分兼容服务没有 /models，改用最小对话请求
            val first = minimalChat(profile, tester, withMaxTokens = true, sessionId = sessionId)
            if (first.first) {
                return@withContext ConnectionTestResult(true, "连接成功，模型可用", System.currentTimeMillis() - started)
            }
            if (first.second.contains("max_tokens") || first.second.contains("HTTP 400")) {
                val second = minimalChat(profile, tester, withMaxTokens = false, sessionId = sessionId)
                if (second.first) {
                    return@withContext ConnectionTestResult(true, "连接成功，模型可用", System.currentTimeMillis() - started)
                }
                return@withContext ConnectionTestResult(false, second.second)
            }
            return@withContext ConnectionTestResult(false, first.second)
        } catch (e: Exception) {
            ConnectionTestResult(false, networkError(e))
        }
    }

    private fun minimalChat(
        profile: ModelProfile,
        tester: OkHttpClient,
        withMaxTokens: Boolean,
        sessionId: String,
    ): Pair<Boolean, String> {
        val payload = ChatRequest(
            model = profile.modelId.trim(),
            messages = listOf(ApiMessage("user", JsonPrimitive("ping"))),
            stream = false,
            maxTokens = if (withMaxTokens) 8 else null,
        )
        val request = Request.Builder()
            .url(ApiUrl.chatCompletions(profile.baseUrl))
            .commonHeaders(profile, sessionId)
            .post(json.encodeToString(ChatRequest.serializer(), payload).toRequestBody(JSON_MEDIA))
            .build()
        return tester.newCall(request).execute().use { resp ->
            if (resp.isSuccessful) {
                true to ""
            } else {
                false to httpError(resp.code, resp.body?.string().orEmpty())
            }
        }
    }

    private fun Request.Builder.commonHeaders(
        profile: ModelProfile,
        sessionId: String?,
        accept: String? = null,
    ): Request.Builder {
        header("Authorization", "Bearer ${profile.apiKey.trim()}")
        header("User-Agent", USER_AGENT)
        if (accept != null) header("Accept", accept)
        if (isOpenCodeSessionHost(profile.baseUrl)) {
            header("x-opencode-session", sessionId?.takeIf { it.isNotBlank() } ?: "session-${UUID.randomUUID()}")
        }
        return this
    }

    private fun isOpenCodeSessionHost(baseUrl: String): Boolean {
        val host = try {
            java.net.URI(ApiUrl.normalizeBase(baseUrl) ?: baseUrl.trim()).host?.lowercase()
        } catch (_: Exception) {
            null
        } ?: return false
        return openCodeSessionHosts.any { it.equals(host, ignoreCase = true) || host.endsWith(".${it.lowercase()}") }
    }

    private fun httpError(code: Int, body: String): String {
        val provider = parseProviderMessage(body)
        val base = when (code) {
            400 -> "请求参数有误"
            401 -> "API Key 无效或已过期"
            403 -> "没有访问权限"
            404 -> "接口地址或模型不存在"
            408 -> "请求超时"
            413 -> "请求内容过长"
            429 -> "请求过于频繁或额度不足"
            in 500..599 -> "AI 服务暂时不可用（HTTP $code）"
            else -> "请求失败（HTTP $code）"
        }
        return if (provider.isNullOrBlank()) base else "$base：${provider.take(300)}"
    }

    private fun parseProviderMessage(body: String): String? {
        if (body.isBlank()) return null
        return try {
            val env = json.decodeFromString(ApiErrorEnvelope.serializer(), body)
            env.error?.message?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun networkError(e: Exception): String = when (e) {
        is UnknownHostException -> "无法解析服务器地址，请检查网络或 Base URL"
        is SocketTimeoutException -> "连接超时，请检查网络后重试"
        is SSLException -> "HTTPS 证书校验失败，请检查 Base URL"
        is ConnectException -> "无法连接服务器，请检查网络或 Base URL"
        is IOException -> "网络错误：${e.message ?: "连接中断"}"
        else -> "请求失败：${e.message ?: e.javaClass.simpleName}"
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        const val USER_AGENT = "AiVoiceAssistant/1.0 (Android)"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
