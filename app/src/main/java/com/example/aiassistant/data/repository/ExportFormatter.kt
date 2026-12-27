package com.example.aiassistant.data.repository

import com.example.aiassistant.domain.model.ChatMessage
import com.example.aiassistant.domain.model.ChatRole
import com.example.aiassistant.domain.model.ConversationSource
import com.example.aiassistant.domain.model.MessageStatus
import com.example.aiassistant.util.TimeFormat
import java.time.ZoneId

/** 导出当前（唯一）会话的 Markdown；不包含系统提示词、思考过程、API Key 或图片二进制。 */
object ExportFormatter {
    fun conversationMarkdown(
        session: ChatSession,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = buildString {
        appendLine("# ${session.title.ifBlank { "对话" }}")
        appendLine()
        appendLine("- 来源：${if (session.source == ConversationSource.VOICE) "语音对话" else "文字对话"}")
        appendLine("- 创建时间：${TimeFormat.export(session.createdAt, zone)}")
        appendLine("- 更新时间：${TimeFormat.export(session.updatedAt, zone)}")
        appendLine("- 说明：本应用不保存会话历史，此文件由用户主动导出；图片仅以文件名占位，不包含在导出文件中。")
        appendLine()
        if (session.messages.isEmpty()) {
            appendLine("（暂无消息）")
            return@buildString
        }
        for (msg in session.messages) {
            val roleLabel = when (msg.role) {
                ChatRole.USER -> "用户"
                ChatRole.ASSISTANT -> "助手"
                ChatRole.SYSTEM -> "系统"
            }
            val meta = buildList {
                add(TimeFormat.export(msg.createdAt, zone))
                if (msg.role == ChatRole.ASSISTANT) {
                    msg.modelLabel?.takeIf { it.isNotBlank() }?.let { add(it) }
                    when (msg.status) {
                        MessageStatus.STOPPED -> add("已停止")
                        MessageStatus.ERROR -> add("失败")
                        else -> Unit
                    }
                }
            }.joinToString(" · ")
            appendLine("## $roleLabel（$meta）")
            appendLine()
            val body = msg.content.trim()
            if (body.isNotEmpty()) {
                appendLine(body)
                appendLine()
            }
            if (msg.status == MessageStatus.ERROR && !msg.error.isNullOrBlank()) {
                appendLine("> 错误：${msg.error}")
                appendLine()
            }
            for (att in msg.attachments) {
                appendLine("[图片：${att.path}]")
                appendLine()
            }
        }
    }
}

class ExportManager(
    private val sessionStore: ChatSessionStore,
) {
    /** 当前没有会话或没有消息时返回 null。 */
    fun currentMarkdown(): String? {
        val session = sessionStore.current() ?: return null
        if (session.messages.isEmpty()) return null
        return ExportFormatter.conversationMarkdown(session)
    }
}
