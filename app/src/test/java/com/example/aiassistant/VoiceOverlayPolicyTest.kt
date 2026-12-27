package com.example.aiassistant

import com.example.aiassistant.voice.VoicePhase
import com.example.aiassistant.voice.VoiceSessionRules
import com.example.aiassistant.voice.VoiceUiState
import com.example.aiassistant.voice.overlay.VoiceOverlayPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceOverlayPolicyTest {
    private fun state(
        phase: VoicePhase,
        status: String = "状态",
        user: String? = null,
        assistant: String = "",
        notice: String? = null,
        running: Boolean = true,
    ) = VoiceUiState(
        phase = phase,
        serviceRunning = running,
        statusText = status,
        lastUserText = user,
        assistantPartial = assistant,
        notice = notice,
    )

    @Test
    fun visibleOnlyDuringActiveConversationPhases() {
        val visible = setOf(
            VoicePhase.LISTENING, VoicePhase.RECOGNIZING, VoicePhase.THINKING,
            VoicePhase.SPEAKING, VoicePhase.PAUSED, VoicePhase.ERROR,
        )
        for (phase in VoicePhase.entries) {
            val model = VoiceOverlayPolicy.build(state(phase), enabled = true, hasPermission = true)
            assertEquals("phase=$phase", phase in visible, model.visible)
        }
    }

    @Test
    fun hiddenWhenDisabledOrNoPermissionOrServiceStopped() {
        val s = state(VoicePhase.LISTENING, user = "你好")
        assertFalse(VoiceOverlayPolicy.build(s, enabled = false, hasPermission = true).visible)
        assertFalse(VoiceOverlayPolicy.build(s, enabled = true, hasPermission = false).visible)
        assertFalse(VoiceOverlayPolicy.build(s.copy(serviceRunning = false), enabled = true, hasPermission = true).visible)
    }

    @Test
    fun buildsStatusUserAndStreamingAssistantText() {
        val s = state(
            VoicePhase.SPEAKING,
            status = "正在回答…",
            user = "  北京明天天气怎么样  ",
            assistant = "北京明天晴间多云，**注意保暖**。",
            notice = "忽略我",
        )
        val m = VoiceOverlayPolicy.build(s, enabled = true, hasPermission = true)
        assertTrue(m.visible)
        assertEquals("正在回答…", m.statusText)
        assertEquals("北京明天天气怎么样", m.userText)
        assertNotNull(m.assistantText)
        assertTrue(m.assistantText!!.contains("北京明天晴间多云"))
        assertTrue(m.assistantText!!.contains("注意保暖"))
        assertFalse(m.assistantText!!.contains("**"))
        assertFalse(m.assistantText!!.contains("忽略我"))
    }

    @Test
    fun speakingWithoutStreamingFallsBackToNotice() {
        val wakeReply = state(VoicePhase.SPEAKING, status = "我在呢，请说", notice = "我在呢，请说")
        val m1 = VoiceOverlayPolicy.build(wakeReply, enabled = true, hasPermission = true)
        assertEquals("我在呢，请说", m1.assistantText)

        val prompt = state(VoicePhase.SPEAKING, status = "请先配置模型", notice = "请先在设置中配置 AI 模型")
        val m2 = VoiceOverlayPolicy.build(prompt, enabled = true, hasPermission = true)
        assertEquals("请先在设置中配置 AI 模型", m2.assistantText)

        // 非 SPEAKING 阶段不使用 notice 作为助手文本
        val recognizing = state(VoicePhase.RECOGNIZING, status = "正在识别…", notice = "不该显示")
        assertNull(VoiceOverlayPolicy.build(recognizing, true, true).assistantText)
    }

    @Test
    fun emptyTextsBecomeNull() {
        val m = VoiceOverlayPolicy.build(
            state(VoicePhase.LISTENING, user = "   ", assistant = "  "),
            enabled = true,
            hasPermission = true,
        )
        assertNull(m.userText)
        assertNull(m.assistantText)
        assertEquals("状态", m.statusText)
    }

    @Test
    fun longAssistantTextKeepsTailWithEllipsisPrefix() {
        val long = (1..300).joinToString("") { ('a' + (it % 26)).toString() }
        val cleaned = VoiceOverlayPolicy.cleanAssistantText(long, maxChars = 50)
        assertTrue(cleaned.startsWith("…"))
        assertEquals(51, cleaned.length)
        assertTrue(cleaned.endsWith(long.takeLast(50)))
        // 换行由 SpeechTextCleaner 转为逗号，多余空白归一化
        assertEquals("第一行，第二行", VoiceOverlayPolicy.cleanAssistantText("第一行\n\n   第二行"))
        // 短文本不截断
        assertEquals("你好", VoiceOverlayPolicy.cleanAssistantText("你好", maxChars = 50))
    }

    @Test
    fun statusTextMatchesVoiceRules() {
        val s = state(VoicePhase.LISTENING, status = "").let {
            it.copy(statusText = VoiceSessionRules.statusText(it))
        }
        val m = VoiceOverlayPolicy.build(s, enabled = true, hasPermission = true)
        assertEquals(VoiceSessionRules.statusText(s), m.statusText)
        assertTrue(m.statusText.isNotBlank())
    }
}
