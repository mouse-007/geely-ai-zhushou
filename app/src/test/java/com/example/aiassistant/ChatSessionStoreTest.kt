package com.example.aiassistant

import com.example.aiassistant.data.repository.ChatSessionStore
import com.example.aiassistant.domain.model.ChatMessage
import com.example.aiassistant.domain.model.ChatRole
import com.example.aiassistant.domain.model.ConversationSource
import com.example.aiassistant.domain.model.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSessionStoreTest {
    private fun msg(id: String, role: ChatRole, content: String, cid: String) = ChatMessage(
        id = id,
        conversationId = cid,
        role = role,
        content = content,
        status = MessageStatus.COMPLETE,
        createdAt = 1L,
    )

    @Test
    fun startsEmpty_andNewStoreHasNoHistory() {
        val store = ChatSessionStore()
        assertNull(store.current())
        val s = store.startNewSession(source = ConversationSource.TEXT)
        assertEquals("新对话", s.title)
        assertTrue(s.messages.isEmpty())
        assertNotNull(store.current())
        // 另一个 store 代表进程重启：完全不共享历史
        assertNull(ChatSessionStore().current())
    }

    @Test
    fun startNewSessionReplacesPrevious_oneSessionOnly() {
        val store = ChatSessionStore()
        val first = store.startNewSession(source = ConversationSource.VOICE)
        assertTrue(store.appendMessage(first.id, msg("m1", ChatRole.USER, "你好", first.id)))
        val second = store.startNewSession(source = ConversationSource.VOICE)
        assertEquals(second.id, store.current()?.id)
        assertTrue(store.current()!!.messages.isEmpty())
        assertFalse("旧会话不能再被写入", store.appendMessage(first.id, msg("m2", ChatRole.USER, "旧", first.id)))
        assertEquals(0, store.session.value?.messages?.size ?: 0)
    }

    @Test
    fun appendUpdateDeleteAndRemoveTail() {
        val store = ChatSessionStore()
        val s = store.startNewSession(source = ConversationSource.TEXT)
        assertTrue(store.appendMessage(s.id, msg("u1", ChatRole.USER, "问", s.id)))
        assertTrue(store.appendMessage(s.id, msg("a1", ChatRole.ASSISTANT, "答", s.id)))
        assertTrue(store.appendMessage(s.id, msg("u2", ChatRole.USER, "再问", s.id)))
        assertTrue(store.appendMessage(s.id, msg("a2", ChatRole.ASSISTANT, "再答", s.id)))
        assertEquals(4, store.current()!!.messages.size)

        assertTrue(store.updateMessage(s.id, msg("a2", ChatRole.ASSISTANT, "再答（改）", s.id)))
        assertEquals("再答（改）", store.current()!!.messages.last().content)

        assertTrue(store.deleteMessage(s.id, "a1"))
        assertEquals(listOf("u1", "u2", "a2"), store.current()!!.messages.map { it.id })

        // 保留前 2 条（u1、u2），移除末尾的 a2
        val removed = store.removeMessagesFrom(s.id, 2)
        assertEquals(listOf("a2"), removed.map { it.id })
        assertEquals(listOf("u1", "u2"), store.current()!!.messages.map { it.id })
    }

    @Test
    fun updateTitleProfileSystemPrompt() {
        val store = ChatSessionStore()
        val s = store.startNewSession(source = ConversationSource.TEXT)
        assertTrue(store.updateTitle(s.id, "问天气"))
        assertTrue(store.updateProfile(s.id, "p1"))
        assertTrue(store.updateSystemPrompt(s.id, "  你是助手  "))
        assertEquals("问天气", store.current()?.title)
        assertEquals("p1", store.current()?.profileId)
        assertEquals("你是助手", store.current()?.systemPrompt)
        assertTrue(store.updateSystemPrompt(s.id, "   "))
        assertNull(store.current()?.systemPrompt)
    }

    @Test
    fun discardIfEmptyOnlyForCurrentEmptySession() {
        val store = ChatSessionStore()
        val s = store.startNewSession(source = ConversationSource.VOICE)
        assertTrue(store.discardIfEmpty(s.id))
        assertNull(store.current())

        val s2 = store.startNewSession(source = ConversationSource.VOICE)
        store.appendMessage(s2.id, msg("u1", ChatRole.USER, "你好", s2.id))
        assertFalse(store.discardIfEmpty(s2.id))
        assertNotNull(store.current())
        // 旧 id 不会影响当前会话
        assertFalse(store.discardIfEmpty("other-id"))
        assertNotNull(store.current())
    }

    @Test
    fun voiceDefaultTitle() {
        val store = ChatSessionStore()
        val s = store.startNewSession(source = ConversationSource.VOICE)
        assertEquals("语音对话", s.title)
        val s2 = store.startNewSession(source = ConversationSource.TEXT, title = "指定标题")
        assertEquals("指定标题", s2.title)
    }
}
