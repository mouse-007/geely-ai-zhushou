package com.example.aiassistant

import com.example.aiassistant.data.repository.ChatSession
import com.example.aiassistant.data.repository.ChatSessionStore
import com.example.aiassistant.data.repository.ExportFormatter
import com.example.aiassistant.data.repository.ExportManager
import com.example.aiassistant.domain.model.Attachment
import com.example.aiassistant.domain.model.ChatMessage
import com.example.aiassistant.domain.model.ChatRole
import com.example.aiassistant.domain.model.ConversationSource
import com.example.aiassistant.domain.model.MessageSource
import com.example.aiassistant.domain.model.MessageStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class ExportFormatterTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val messages = listOf(
        ChatMessage(
            id = "m1",
            conversationId = "s1",
            role = ChatRole.USER,
            content = "这张图片里有什么？",
            attachments = listOf(Attachment("img-1.jpg", "image/jpeg", 800, 600)),
            source = MessageSource.VOICE,
            createdAt = 1_700_000_010_000,
        ),
        ChatMessage(
            id = "m2",
            conversationId = "s1",
            role = ChatRole.ASSISTANT,
            content = "是一只猫。",
            reasoning = "观察图片中的耳朵和尾巴",
            modelLabel = "DeepSeek · deepseek-chat",
            status = MessageStatus.COMPLETE,
            source = MessageSource.VOICE,
            createdAt = 1_700_000_020_000,
        ),
        ChatMessage(
            id = "m3",
            conversationId = "s1",
            role = ChatRole.ASSISTANT,
            content = "",
            status = MessageStatus.ERROR,
            error = "API Key 无效",
            modelLabel = "DeepSeek · deepseek-chat",
            createdAt = 1_700_000_030_000,
        ),
    )
    private val session = ChatSession(
        id = "s1",
        title = "测试对话",
        systemPrompt = "secret system prompt",
        profileId = "p1",
        source = ConversationSource.VOICE,
        createdAt = 1_700_000_000_000,
        updatedAt = 1_700_000_100_000,
        messages = messages,
    )

    @Test
    fun markdownContainsCurrentSessionAndMessages() {
        val md = ExportFormatter.conversationMarkdown(session, zone)
        assertTrue(md.startsWith("# 测试对话"))
        assertTrue(md.contains("语音对话"))
        assertTrue(md.contains("不保存会话历史"))
        assertTrue(md.contains("## 用户"))
        assertTrue(md.contains("这张图片里有什么？"))
        assertTrue(md.contains("[图片：img-1.jpg]"))
        assertTrue(md.contains("## 助手"))
        assertTrue(md.contains("是一只猫。"))
        assertTrue(md.contains("DeepSeek · deepseek-chat"))
        assertTrue(md.contains("> 错误：API Key 无效"))
        assertFalse("Markdown 不包含系统提示词", md.contains("secret system prompt"))
        assertFalse("Markdown 不包含思考过程", md.contains("观察图片中的耳朵和尾巴"))
    }

    @Test
    fun markdownHandlesEmptyConversation() {
        val md = ExportFormatter.conversationMarkdown(session.copy(title = "", messages = emptyList()), zone)
        assertTrue(md.startsWith("# 对话"))
        assertTrue(md.contains("暂无消息"))
    }

    @Test
    fun exportManagerOnlyExportsCurrentMemorySession() {
        val store = ChatSessionStore()
        val manager = ExportManager(store)
        assertNull("没有会话时无可导出", manager.currentMarkdown())

        val s = store.startNewSession(source = ConversationSource.TEXT)
        assertNull("空会话不应导出", manager.currentMarkdown())

        store.appendMessage(
            s.id,
            ChatMessage(
                id = "u1",
                conversationId = s.id,
                role = ChatRole.USER,
                content = "现在天气怎么样",
                createdAt = 100L,
            ),
        )
        val md = manager.currentMarkdown()
        assertNotNull(md)
        assertTrue(md!!.contains("现在天气怎么样"))

        // 开始新会话后旧的导出内容立即消失（不落库、不保留历史）
        val newId = store.startNewSession(source = ConversationSource.TEXT).id
        assertNull(manager.currentMarkdown())
        store.appendMessage(
            newId,
            ChatMessage(
                id = "u2",
                conversationId = newId,
                role = ChatRole.USER,
                content = "明天会下雨吗",
                createdAt = 200L,
            ),
        )
        val md2 = manager.currentMarkdown()!!
        assertTrue(md2.contains("明天会下雨吗"))
        assertFalse(md2.contains("现在天气怎么样"))
    }
}
