package com.example.aiassistant.data.repository

import com.example.aiassistant.domain.model.ChatMessage
import com.example.aiassistant.domain.model.ConversationSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * 当前会话（纯内存、绝不落库）。全 App 任何时刻最多只有一个 [ChatSession]；
 * 每次唤醒/「新对话」会整体替换。进程结束即清空。
 */
data class ChatSession(
    val id: String,
    val title: String,
    val systemPrompt: String? = null,
    val profileId: String? = null,
    val source: ConversationSource = ConversationSource.TEXT,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<ChatMessage> = emptyList(),
)

class ChatSessionStore(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val _session = MutableStateFlow<ChatSession?>(null)
    val session: StateFlow<ChatSession?> = _session.asStateFlow()

    fun current(): ChatSession? = _session.value

    fun currentId(): String? = _session.value?.id

    fun startNewSession(
        id: String = UUID.randomUUID().toString(),
        source: ConversationSource,
        systemPrompt: String? = null,
        profileId: String? = null,
        title: String? = null,
    ): ChatSession = synchronized(lock) {
        val now = nowMs()
        val newSession = ChatSession(
            id = id,
            title = title ?: if (source == ConversationSource.VOICE) "语音对话" else "新对话",
            systemPrompt = systemPrompt?.takeIf { it.isNotBlank() },
            profileId = profileId,
            source = source,
            createdAt = now,
            updatedAt = now,
            messages = emptyList(),
        )
        _session.value = newSession
        newSession
    }

    /** 清空当前会话（不保留空壳）。 */
    fun clear() {
        synchronized(lock) { _session.value = null }
    }

    /** 若当前仍是该会话且没有任何消息，则丢弃空会话。返回是否丢弃。 */
    fun discardIfEmpty(sessionId: String): Boolean = synchronized(lock) {
        val s = _session.value
        if (s != null && s.id == sessionId && s.messages.isEmpty()) {
            _session.value = null
            true
        } else {
            false
        }
    }

    fun appendMessage(sessionId: String, message: ChatMessage): Boolean = synchronized(lock) {
        val s = _session.value ?: return false
        if (s.id != sessionId) return false
        _session.value = s.copy(messages = s.messages + message, updatedAt = nowMs())
        true
    }

    fun updateMessage(sessionId: String, message: ChatMessage): Boolean = synchronized(lock) {
        val s = _session.value ?: return false
        if (s.id != sessionId) return false
        val idx = s.messages.indexOfFirst { it.id == message.id }
        if (idx < 0) return false
        val updated = s.messages.toMutableList()
        updated[idx] = message
        _session.value = s.copy(messages = updated, updatedAt = nowMs())
        true
    }

    fun deleteMessage(sessionId: String, messageId: String): Boolean = synchronized(lock) {
        val s = _session.value ?: return false
        if (s.id != sessionId) return false
        val remaining = s.messages.filterNot { it.id == messageId }
        if (remaining.size == s.messages.size) return false
        _session.value = s.copy(messages = remaining, updatedAt = nowMs())
        true
    }

    /** 保留前 keepCount 条消息，返回被移除的消息（用于清理末尾助手消息并重新生成）。 */
    fun removeMessagesFrom(sessionId: String, keepCount: Int): List<ChatMessage> = synchronized(lock) {
        val s = _session.value ?: return emptyList()
        if (s.id != sessionId) return emptyList()
        val keep = keepCount.coerceIn(0, s.messages.size)
        if (keep == s.messages.size) return emptyList()
        val removed = s.messages.subList(keep, s.messages.size).toList()
        _session.value = s.copy(messages = s.messages.take(keep), updatedAt = nowMs())
        removed
    }

    fun updateTitle(sessionId: String, title: String): Boolean = update(sessionId) { it.copy(title = title) }

    fun updateProfile(sessionId: String, profileId: String?): Boolean = update(sessionId) { it.copy(profileId = profileId) }

    fun updateSystemPrompt(sessionId: String, prompt: String?): Boolean =
        update(sessionId) { it.copy(systemPrompt = prompt?.trim()?.takeIf { p -> p.isNotBlank() }) }

    fun touch(sessionId: String): Boolean = update(sessionId) { it }

    private fun update(sessionId: String, transform: (ChatSession) -> ChatSession): Boolean = synchronized(lock) {
        val s = _session.value ?: return false
        if (s.id != sessionId) return false
        _session.value = transform(s).copy(updatedAt = nowMs())
        true
    }
}
