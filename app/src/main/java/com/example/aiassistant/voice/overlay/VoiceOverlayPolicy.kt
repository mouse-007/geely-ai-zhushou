package com.example.aiassistant.voice.overlay

import com.example.aiassistant.voice.VoicePhase
import com.example.aiassistant.voice.VoiceUiState
import com.example.aiassistant.voice.tts.SpeechTextCleaner

/** 顶部浮窗要展示的内容模型（纯数据，便于单测）。 */
data class VoiceOverlayModel(
    val visible: Boolean = false,
    val phase: VoicePhase = VoicePhase.OFF,
    val statusText: String = "",
    val userText: String? = null,
    val assistantText: String? = null,
)

object VoiceOverlayPolicy {
    const val MAX_ASSISTANT_CHARS = 180

    /** 语音会话进行中的阶段才显示浮窗；待唤醒/未开启不显示。 */
    private val VISIBLE_PHASES = setOf(
        VoicePhase.LISTENING,
        VoicePhase.RECOGNIZING,
        VoicePhase.THINKING,
        VoicePhase.SPEAKING,
        VoicePhase.PAUSED,
        VoicePhase.ERROR,
    )

    fun build(state: VoiceUiState, enabled: Boolean, hasPermission: Boolean): VoiceOverlayModel {
        if (!enabled || !hasPermission || !state.serviceRunning || state.phase !in VISIBLE_PHASES) {
            return VoiceOverlayModel(visible = false, phase = state.phase)
        }
        val user = state.lastUserText?.trim()?.takeIf { it.isNotEmpty() }
        val streaming = state.assistantPartial.trim().takeIf { it.isNotEmpty() }
        // SPEAKING 且尚无流式回答文本时（唤醒回应、早退提示语）用 notice 作为助手文本
        val noticeFallback = if (state.phase == VoicePhase.SPEAKING) {
            state.notice?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val assistant = (streaming ?: noticeFallback)
            ?.let { cleanAssistantText(it) }
            ?.takeIf { it.isNotEmpty() }
        val status = state.statusText.ifBlank { "正在聆听…" }
        return VoiceOverlayModel(
            visible = true,
            phase = state.phase,
            statusText = status,
            userText = user,
            assistantText = assistant,
        )
    }

    /** 清理 Markdown/代码并归一化空白，只保留末尾 [maxChars] 字（超出加省略号前缀）。 */
    fun cleanAssistantText(raw: String, maxChars: Int = MAX_ASSISTANT_CHARS): String {
        val cleaned = runCatching { SpeechTextCleaner.clean(raw) }.getOrDefault(raw)
        val normalized = cleaned.replace(Regex("\\s+"), " ").trim()
        if (normalized.length <= maxChars) return normalized
        return "…" + normalized.takeLast(maxChars)
    }
}
