package com.example.aiassistant

import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.DEFAULT_VOICE_PROMPT
import com.example.aiassistant.voice.VoicePhase
import com.example.aiassistant.voice.VoiceSessionRules
import com.example.aiassistant.voice.VoiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionRulesTest {
    @Test
    fun exitCommandsMatchExactShortPhrasesOnly() {
        assertTrue(VoiceSessionRules.isExitCommand("退出"))
        assertTrue(VoiceSessionRules.isExitCommand("退出。"))
        assertTrue(VoiceSessionRules.isExitCommand(" 再见！ "))
        assertTrue(VoiceSessionRules.isExitCommand("结束对话"))
        assertTrue(VoiceSessionRules.isExitCommand("没事了"))
        assertTrue(VoiceSessionRules.isExitCommand("退出吧"))
        assertTrue(VoiceSessionRules.isExitCommand("再见啦"))
        assertTrue(VoiceSessionRules.isExitCommand("不聊了哈"))
        assertFalse(VoiceSessionRules.isExitCommand("再见是什么意思"))
        assertFalse(VoiceSessionRules.isExitCommand("退出登录怎么操作"))
        assertFalse(VoiceSessionRules.isExitCommand(""))
        assertFalse(VoiceSessionRules.isExitCommand("。！"))
    }

    @Test
    fun utteranceEndpointNeedsSpeechAndSilenceOrMaxLength() {
        assertFalse(VoiceSessionRules.shouldEndUtterance(hadSpeech = false, silenceMs = 5000, utteranceMs = 0))
        assertFalse(VoiceSessionRules.shouldEndUtterance(hadSpeech = true, silenceMs = 1199, utteranceMs = 2000))
        assertTrue(VoiceSessionRules.shouldEndUtterance(hadSpeech = true, silenceMs = 1200, utteranceMs = 2000))
        assertFalse(VoiceSessionRules.shouldEndUtterance(hadSpeech = true, silenceMs = 0, utteranceMs = 29_999))
        assertTrue(VoiceSessionRules.shouldEndUtterance(hadSpeech = true, silenceMs = 0, utteranceMs = 30_000))
    }

    @Test
    fun listeningReliabilityHelpers() {
        assertEquals(1200, VoiceSessionRules.ENDPOINT_SILENCE_MS)
        assertEquals(30_000, VoiceSessionRules.MAX_UTTERANCE_MS)

        val frame = FloatArray(512) { if (it % 2 == 0) 0.05f else -0.05f }
        assertEquals(0.05f, VoiceSessionRules.framePeak(frame), 1e-4f)
        assertEquals(0.05f, VoiceSessionRules.frameRms(frame), 1e-4f)
        assertTrue(VoiceSessionRules.isEnergeticSpeech(0.05f, 0.05f))
        assertFalse(VoiceSessionRules.isEnergeticSpeech(0.01f, 0.01f))
        assertFalse(VoiceSessionRules.isEnergeticSpeech(0.05f, 0.001f))
        assertFalse(VoiceSessionRules.isEnergeticSpeech(0f, 0f))

        assertTrue(VoiceSessionRules.shouldExtendTimeout(hadSpeech = false, hadRecentVoiceActivity = true, extensionsUsed = 0))
        assertTrue(VoiceSessionRules.shouldExtendTimeout(hadSpeech = false, hadRecentVoiceActivity = true, extensionsUsed = 1))
        assertFalse(VoiceSessionRules.shouldExtendTimeout(hadSpeech = false, hadRecentVoiceActivity = true, extensionsUsed = 2))
        assertFalse(VoiceSessionRules.shouldExtendTimeout(hadSpeech = false, hadRecentVoiceActivity = false, extensionsUsed = 0))
        assertFalse(VoiceSessionRules.shouldExtendTimeout(hadSpeech = true, hadRecentVoiceActivity = true, extensionsUsed = 0))

        assertFalse(VoiceSessionRules.shouldResumeDuringRecognizing(2))
        assertTrue(VoiceSessionRules.shouldResumeDuringRecognizing(3))
    }

    @Test
    fun followUpTimeoutCoerced() {
        assertEquals(5_000L, VoiceSessionRules.followUpTimeoutMs(1))
        assertEquals(10_000L, VoiceSessionRules.followUpTimeoutMs(10))
        assertEquals(30_000L, VoiceSessionRules.followUpTimeoutMs(100))
    }

    @Test
    fun voicePromptCombinesGlobalAndVoiceStyle() {
        val s = AppSettings(defaultSystemPrompt = "全局设定", voiceSystemPrompt = "语音风格")
        assertEquals("全局设定\n\n语音风格", VoiceSessionRules.buildVoiceSystemPrompt(s))
        val s2 = AppSettings(defaultSystemPrompt = "", voiceSystemPrompt = "语音风格")
        assertEquals("语音风格", VoiceSessionRules.buildVoiceSystemPrompt(s2))
        val s3 = AppSettings(defaultSystemPrompt = "", voiceSystemPrompt = "")
        assertEquals(DEFAULT_VOICE_PROMPT, VoiceSessionRules.buildVoiceSystemPrompt(s3))
    }

    @Test
    fun statusTextReflectsPhaseAndNotice() {
        assertEquals(
            "说「你好小助手」唤醒我",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.IDLE, wakeWord = "你好小助手")),
        )
        assertEquals(
            "请继续提问，或说“退出”",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.LISTENING, isFollowUp = true)),
        )
        assertEquals(
            "正在聆听…",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.LISTENING, isFollowUp = false)),
        )
        assertEquals(
            "正在识别…",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.RECOGNIZING)),
        )
        assertEquals(
            "没听清，请再说一遍",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.RECOGNIZING, notice = "没听清，请再说一遍")),
        )
        assertEquals(
            "上次请求失败：网络错误",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.IDLE, notice = "上次请求失败：网络错误")),
        )
        assertEquals(
            "出错了",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.ERROR, error = "出错了")),
        )
        assertEquals(
            "未开启语音唤醒",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.OFF)),
        )
        assertEquals(
            "正在回答…",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.SPEAKING)),
        )
        assertEquals(
            "我在呢，请说",
            VoiceSessionRules.statusText(VoiceUiState(phase = VoicePhase.SPEAKING, notice = "我在呢，请说")),
        )
    }

    @Test
    fun wakeGraceWindowIsShortButCoversOneShotSpeech() {
        assertTrue(VoiceSessionRules.WAKE_GRACE_MS in 500L..1_200L)
    }
}
