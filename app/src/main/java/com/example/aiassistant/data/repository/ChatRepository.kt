package com.example.aiassistant.data.repository

import android.net.Uri
import com.example.aiassistant.data.remote.ApiMessage
import com.example.aiassistant.data.remote.ChatRequestBuilder
import com.example.aiassistant.data.remote.ConnectionTestResult
import com.example.aiassistant.data.remote.OpenAiClient
import com.example.aiassistant.data.remote.RequestMessage
import com.example.aiassistant.data.remote.StreamEvent
import com.example.aiassistant.data.settings.SettingsRepository
import com.example.aiassistant.device.DeviceCommandExtraction
import com.example.aiassistant.device.DeviceCommandJson
import com.example.aiassistant.domain.model.Attachment
import com.example.aiassistant.domain.model.ChatMessage
import com.example.aiassistant.domain.model.ChatRole
import com.example.aiassistant.domain.model.ConversationSource
import com.example.aiassistant.domain.model.MessageSource
import com.example.aiassistant.domain.model.MessageStatus
import com.example.aiassistant.domain.model.ModelProfile
import com.example.aiassistant.voice.PersonaCatalog
import com.example.aiassistant.voice.PersonaPromptComposer
import com.example.aiassistant.voice.UserEmotionDetector
import com.example.aiassistant.weather.WeatherService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

sealed interface SendResult {
    data class Completed(val assistantMessageId: String) : SendResult
    data class Stopped(val assistantMessageId: String?) : SendResult
    data class Failed(val assistantMessageId: String?, val message: String) : SendResult
}

data class ActiveStream(
    val conversationId: String,
    val assistantMessageId: String,
    val content: String,
    val reasoning: String,
)

/**
 * 单会话聊天仓库（纯内存）：
 * - 当前会话由 [ChatSessionStore] 持有，不写数据库；每次唤醒/新对话调用 [startNewSession] 整体替换
 * - 天气轮次会在本轮请求的 system 提示词中临时注入 Open-Meteo 实时数据上下文，最终回答仍由大模型生成
 * - 流式生成结束后才把助手消息写入内存会话；取消时若会话仍是当前会话则保存已生成部分
 */
class ChatRepository(
    private val sessionStore: ChatSessionStore,
    private val settingsRepository: SettingsRepository,
    private val openAiClient: OpenAiClient,
    private val attachmentStore: AttachmentStore,
    private val weatherService: WeatherService,
) {
    private val lock = Any()
    private val emotionDetector = UserEmotionDetector()
    private val _activeStreams = MutableStateFlow<Map<String, ActiveStream>>(emptyMap())
    val activeStreams: StateFlow<Map<String, ActiveStream>> = _activeStreams.asStateFlow()
    private var activeJob: Job? = null

    val session: StateFlow<ChatSession?> = sessionStore.session

    fun currentSession(): ChatSession? = sessionStore.current()

    fun currentSessionId(): String? = sessionStore.currentId()

    /** 没有当前会话时创建一个空会话；已有会话时原样返回。 */
    fun ensureSession(
        source: ConversationSource = ConversationSource.TEXT,
        systemPrompt: String? = null,
        profileId: String? = null,
    ): ChatSession {
        sessionStore.current()?.let { return it }
        return startNewSession(source = source, systemPrompt = systemPrompt, profileId = profileId)
    }

    /**
     * 开始全新的当前会话：取消正在进行的生成、清空流式状态、删除旧会话的本地图片、重置天气上下文。
     * 语音唤醒和「新对话」都调用此方法；旧会话的迟到回调会因会话 id 不匹配而被丢弃。
     */
    fun startNewSession(
        id: String = UUID.randomUUID().toString(),
        source: ConversationSource,
        systemPrompt: String? = null,
        profileId: String? = null,
        title: String? = null,
    ): ChatSession {
        cancelActiveGeneration()
        val oldMessages = sessionStore.current()?.messages.orEmpty()
        oldMessages.forEach { attachmentStore.deleteAll(it.attachments) }
        synchronized(lock) { _activeStreams.value = emptyMap() }
        weatherService.reset()
        return sessionStore.startNewSession(
            id = id,
            source = source,
            systemPrompt = systemPrompt,
            profileId = profileId,
            title = title,
        )
    }

    fun discardSessionIfEmpty(sessionId: String): Boolean {
        val discarded = sessionStore.discardIfEmpty(sessionId)
        if (discarded) weatherService.reset()
        return discarded
    }

    private fun cancelActiveGeneration() {
        val job = synchronized(lock) { activeJob }
        job?.cancel()
        synchronized(lock) { activeJob = null }
    }

    fun setSessionProfile(sessionId: String, profileId: String?) {
        sessionStore.updateProfile(sessionId, profileId)
    }

    fun setSessionSystemPrompt(sessionId: String, prompt: String?) {
        sessionStore.updateSystemPrompt(sessionId, prompt)
    }

    suspend fun importImage(uri: Uri): Result<Attachment> = attachmentStore.importImage(uri)

    fun deleteAttachment(attachment: Attachment) = attachmentStore.delete(attachment)

    fun isStreaming(conversationId: String): Boolean = _activeStreams.value.containsKey(conversationId)

    suspend fun testProfile(profile: ModelProfile): ConnectionTestResult = openAiClient.testConnection(profile)

    /**
     * 发送一条用户消息并流式接收助手回复。调用方在需要时取消协程；取消时若会话未被替换，
     * 已生成的部分会作为 STOPPED 消息保存在内存中。
     */
    suspend fun sendUserMessage(
        conversationId: String,
        text: String,
        attachments: List<Attachment> = emptyList(),
        source: MessageSource = MessageSource.TEXT,
        onDelta: ((contentDelta: String, reasoningDelta: String) -> Unit)? = null,
    ): SendResult {
        if (text.isBlank() && attachments.isEmpty()) return SendResult.Failed(null, "请输入内容")
        if (isStreaming(conversationId)) return SendResult.Failed(null, "正在生成回复，请稍候")
        val session = sessionStore.current()
        if (session == null || session.id != conversationId) {
            return SendResult.Failed(null, "会话已更换，请重新发送")
        }
        val now = System.currentTimeMillis()
        val isFirstUser = session.messages.none { it.role == ChatRole.USER }
        val userMessage = ChatMessage(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            role = ChatRole.USER,
            content = text.trim(),
            attachments = attachments,
            status = MessageStatus.COMPLETE,
            source = source,
            createdAt = now,
        )
        if (!sessionStore.appendMessage(conversationId, userMessage)) {
            return SendResult.Failed(null, "会话已更换，请重新发送")
        }
        if (isFirstUser) {
            sessionStore.updateTitle(conversationId, makeTitle(text, attachments, session.source))
        } else {
            sessionStore.touch(conversationId)
        }
        return generateReply(conversationId, source, onDelta)
    }

    /** 重新生成最后一条助手回复（天气轮次也会重新获取/复用天气上下文并由模型重新回答）。 */
    suspend fun regenerateLast(
        conversationId: String,
        onDelta: ((contentDelta: String, reasoningDelta: String) -> Unit)? = null,
    ): SendResult {
        if (isStreaming(conversationId)) return SendResult.Failed(null, "正在生成回复，请稍候")
        val session = sessionStore.current()
        if (session == null || session.id != conversationId) return SendResult.Failed(null, "会话已更换")
        val messages = session.messages
        val lastUserIndex = messages.indexOfLast { it.role == ChatRole.USER }
        if (lastUserIndex < 0) return SendResult.Failed(null, "没有可重新生成的消息")
        val removed = sessionStore.removeMessagesFrom(conversationId, lastUserIndex + 1)
        removed.forEach { msg ->
            if (msg.role == ChatRole.ASSISTANT) attachmentStore.deleteAll(msg.attachments)
        }
        return generateReply(conversationId, session.source.toMessageSource(), onDelta)
    }

    /**
     * 仅语音设备指令使用：让模型把一句话解析为结构化设备指令（不写入会话历史、不计入聊天上下文）。
     * 模型不可用/超时/输出无效返回 Unavailable，由调用方回退本地规则。
     */
    suspend fun extractDeviceCommand(text: String): DeviceCommandExtraction {
        val session = sessionStore.current() ?: return DeviceCommandExtraction.Unavailable
        val settings = settingsRepository.settings.first()
        val profile = settings.effectiveProfile(session.profileId) ?: return DeviceCommandExtraction.Unavailable
        val messages = listOf(
            ApiMessage("system", JsonPrimitive(DeviceCommandJson.SYSTEM_PROMPT)),
            ApiMessage("user", JsonPrimitive(text)),
        )
        val content = StringBuilder()
        var failed = false
        val completed: Unit? = try {
            withTimeoutOrNull(DEVICE_COMMAND_TIMEOUT_MS) {
                openAiClient.streamChat(profile, messages, sessionId = session.id).collect { event ->
                    when (event) {
                        is StreamEvent.Delta -> if (event.content.isNotEmpty()) content.append(event.content)
                        is StreamEvent.Failed -> failed = true
                        StreamEvent.Completed -> Unit
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (failed || completed == null) return DeviceCommandExtraction.Unavailable
        val raw = content.toString().trim()
        if (raw.isEmpty()) return DeviceCommandExtraction.Unavailable
        return DeviceCommandJson.parse(raw)
    }

    /** 语音设备指令执行后把「用户指令 + 本地确认语」写入当前会话（不调用大模型）。 */
    suspend fun recordLocalExchange(
        conversationId: String,
        userText: String,
        assistantText: String,
        source: MessageSource,
    ): Boolean {
        val session = sessionStore.current()
        if (session == null || session.id != conversationId) return false
        if (isStreaming(conversationId)) return false
        val now = System.currentTimeMillis()
        val isFirstUser = session.messages.none { it.role == ChatRole.USER }
        val userMessage = ChatMessage(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            role = ChatRole.USER,
            content = userText.trim(),
            status = MessageStatus.COMPLETE,
            source = source,
            createdAt = now,
        )
        if (!sessionStore.appendMessage(conversationId, userMessage)) return false
        if (isFirstUser) {
            sessionStore.updateTitle(conversationId, makeTitle(userText, emptyList(), session.source))
        } else {
            sessionStore.touch(conversationId)
        }
        weatherService.noteTurn(null)
        val assistantMessage = ChatMessage(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            role = ChatRole.ASSISTANT,
            content = assistantText,
            status = MessageStatus.COMPLETE,
            source = source,
            createdAt = now + 1,
        )
        return sessionStore.appendMessage(conversationId, assistantMessage)
    }

    private suspend fun generateReply(
        conversationId: String,
        source: MessageSource,
        onDelta: ((contentDelta: String, reasoningDelta: String) -> Unit)?,
    ): SendResult {
        val session = sessionStore.current()
        if (session == null || session.id != conversationId) return SendResult.Failed(null, "会话已更换")
        val settings = settingsRepository.settings.first()
        val profile = settings.effectiveProfile(session.profileId)
            ?: return failWithoutRequest(conversationId, source, "还没有配置 AI 模型，请先在设置中添加模型")
        val initialMessages = session.messages
        if (initialMessages.isEmpty() || initialMessages.last().role != ChatRole.USER) {
            return failWithoutRequest(conversationId, source, "没有可发送的消息")
        }
        val lastUserText = initialMessages.last().content
        val weatherPlan = weatherService.plan(lastUserText)
        weatherService.noteTurn(weatherPlan)
        // 文本层面的粗略情绪判断（不分析声音）；仅用于本轮临时 system 提示，不写入会话历史
        val detection = if (settings.emotionEnabled) emotionDetector.detect(lastUserText) else null
        val persona = PersonaCatalog.byId(settings.personaId)

        val assistantId = UUID.randomUUID().toString()
        if (!registerStream(conversationId, assistantId, currentCoroutineContext()[Job])) {
            return SendResult.Failed(null, "正在生成回复，请稍候")
        }
        val startedAt = System.currentTimeMillis()
        val content = StringBuilder()
        val reasoning = StringBuilder()
        var failure: String? = null
        try {
            // 实时的天气数据只在本轮临时注入 system 提示词，不写入会话历史；回答由大模型生成
            val weatherContext = if (weatherPlan != null) weatherService.prepareContext(weatherPlan).contextText else null
            val baseSystemPrompt = session.systemPrompt ?: settings.defaultSystemPrompt
            val systemPrompt = PersonaPromptComposer.buildSystemPrompt(
                basePrompt = baseSystemPrompt,
                persona = persona,
                detection = detection,
                emotionEnabled = settings.emotionEnabled,
                weatherContext = weatherContext,
            )
            if (sessionStore.currentId() != conversationId) {
                return SendResult.Failed(null, "会话已更换")
            }
            val latestMessages = sessionStore.current()?.messages.orEmpty()
            val window = latestMessages
                .filter { it.role != ChatRole.SYSTEM }
                .filter { it.status != MessageStatus.ERROR || it.role == ChatRole.USER }
                .filter { it.role != ChatRole.ASSISTANT || it.content.isNotBlank() || !it.reasoning.isNullOrBlank() }
                .takeLast(MAX_HISTORY_MESSAGES)
            // 截断历史后不要以助手消息开头，兼容要求首条非 system 消息必须为 user 的兼容服务
            val history = window.dropWhile { it.role != ChatRole.USER }
            val requestMessages = buildRequestMessages(systemPrompt, history, profile)
            // 传入会话 id：OpenCode Go 需要稳定的 x-opencode-session，其他服务忽略此参数
            openAiClient.streamChat(profile, requestMessages, sessionId = conversationId).collect { event ->
                when (event) {
                    is StreamEvent.Delta -> {
                        if (event.content.isNotEmpty()) content.append(event.content)
                        if (event.reasoning.isNotEmpty()) reasoning.append(event.reasoning)
                        updateStream(conversationId, assistantId, content.toString(), reasoning.toString())
                        runCatching { onDelta?.invoke(event.content, event.reasoning) }
                    }
                    is StreamEvent.Failed -> failure = event.message
                    StreamEvent.Completed -> Unit
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (sessionStore.currentId() == conversationId) {
                    val partial = content.toString()
                    val partialReasoning = reasoning.toString().ifBlank { null }
                    if (partial.isNotBlank() || partialReasoning != null) {
                        insertAssistant(
                            conversationId = conversationId,
                            id = assistantId,
                            content = partial,
                            reasoning = partialReasoning,
                            profile = profile,
                            status = MessageStatus.STOPPED,
                            error = null,
                            source = source,
                            createdAt = startedAt,
                        )
                        sessionStore.touch(conversationId)
                    }
                }
                unregisterStream(conversationId, assistantId)
            }
            return SendResult.Stopped(if (content.isNotBlank() || reasoning.isNotBlank()) assistantId else null)
        } catch (e: Exception) {
            failure = "生成失败：${e.message ?: e.javaClass.simpleName}"
        } finally {
            unregisterStream(conversationId, assistantId)
        }

        if (sessionStore.currentId() != conversationId) {
            return SendResult.Failed(null, "会话已更换")
        }
        val finalContent = content.toString()
        val finalReasoning = reasoning.toString().ifBlank { null }
        val errorMessage = failure ?: if (finalContent.isBlank() && finalReasoning == null) "模型没有返回内容" else null
        if (errorMessage != null) {
            val inserted = insertAssistant(
                conversationId = conversationId,
                id = assistantId,
                content = finalContent,
                reasoning = finalReasoning,
                profile = profile,
                status = MessageStatus.ERROR,
                error = errorMessage,
                source = source,
                createdAt = startedAt,
            )
            if (!inserted) return SendResult.Failed(null, "会话已更换")
            return SendResult.Failed(assistantId, errorMessage)
        }
        val inserted = insertAssistant(
            conversationId = conversationId,
            id = assistantId,
            content = finalContent,
            reasoning = finalReasoning,
            profile = profile,
            status = MessageStatus.COMPLETE,
            error = null,
            source = source,
            createdAt = startedAt,
        )
        if (!inserted) return SendResult.Failed(null, "会话已更换")
        return SendResult.Completed(assistantId)
    }

    private fun failWithoutRequest(conversationId: String, source: MessageSource, message: String): SendResult {
        val id = UUID.randomUUID().toString()
        if (sessionStore.currentId() == conversationId) {
            insertAssistant(
                conversationId = conversationId,
                id = id,
                content = "",
                reasoning = null,
                profile = null,
                status = MessageStatus.ERROR,
                error = message,
                source = source,
                createdAt = System.currentTimeMillis(),
            )
            return SendResult.Failed(id, message)
        }
        return SendResult.Failed(null, message)
    }

    private fun insertAssistant(
        conversationId: String,
        id: String,
        content: String,
        reasoning: String?,
        profile: ModelProfile?,
        status: MessageStatus,
        error: String?,
        source: MessageSource,
        createdAt: Long,
    ): Boolean {
        val message = ChatMessage(
            id = id,
            conversationId = conversationId,
            role = ChatRole.ASSISTANT,
            content = content,
            reasoning = reasoning,
            modelLabel = profile?.let { "${it.name} · ${it.modelId}" },
            status = status,
            error = error,
            source = source,
            createdAt = createdAt,
        )
        return sessionStore.appendMessage(conversationId, message)
    }

    private fun buildRequestMessages(
        systemPrompt: String?,
        history: List<ChatMessage>,
        profile: ModelProfile,
    ): List<com.example.aiassistant.data.remote.ApiMessage> {
        val request = history.map { msg ->
            val hasImages = msg.role == ChatRole.USER && msg.attachments.isNotEmpty()
            val images = if (hasImages && profile.supportsVision) {
                msg.attachments.mapNotNull { attachmentStore.readAsDataUrl(it) }
            } else {
                emptyList()
            }
            var text = msg.content
            if (hasImages && text.isBlank()) {
                text = if (profile.supportsVision && images.isNotEmpty()) "" else "[用户此前发送了一张图片]"
            }
            RequestMessage(
                role = if (msg.role == ChatRole.USER) "user" else "assistant",
                content = text,
                imageDataUrls = images,
            )
        }
        return ChatRequestBuilder.build(systemPrompt, request)
    }

    private fun registerStream(conversationId: String, assistantId: String, job: Job?): Boolean = synchronized(lock) {
        if (_activeStreams.value.containsKey(conversationId)) return false
        _activeStreams.value = _activeStreams.value + (conversationId to ActiveStream(conversationId, assistantId, "", ""))
        activeJob = job
        true
    }

    private fun updateStream(conversationId: String, assistantId: String, content: String, reasoning: String) = synchronized(lock) {
        val current = _activeStreams.value[conversationId]
        if (current != null && current.assistantMessageId == assistantId) {
            _activeStreams.value = _activeStreams.value + (conversationId to current.copy(content = content, reasoning = reasoning))
        }
    }

    private fun unregisterStream(conversationId: String, assistantId: String) = synchronized(lock) {
        val current = _activeStreams.value[conversationId]
        if (current != null && current.assistantMessageId == assistantId) {
            _activeStreams.value = _activeStreams.value - conversationId
            activeJob = null
        }
    }

    companion object {
        const val MAX_HISTORY_MESSAGES = 20
        private const val DEVICE_COMMAND_TIMEOUT_MS = 6_000L

        fun makeTitle(text: String, attachments: List<Attachment>, source: ConversationSource): String {
            val clean = text.trim().replace(Regex("\\s+"), " ")
            if (clean.isNotEmpty()) {
                return if (clean.length > 24) clean.take(24) + "…" else clean
            }
            return when {
                attachments.isNotEmpty() -> "图片对话"
                source == ConversationSource.VOICE -> "语音对话"
                else -> "新对话"
            }
        }

        fun ConversationSource.toMessageSource(): MessageSource =
            if (this == ConversationSource.VOICE) MessageSource.VOICE else MessageSource.TEXT
    }
}
