package com.example.aiassistant.voice

import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.DEFAULT_VOICE_PROMPT

enum class VoicePhase { OFF, STARTING, IDLE, LISTENING, RECOGNIZING, THINKING, SPEAKING, PAUSED, ERROR }

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.OFF,
    val serviceRunning: Boolean = false,
    val wakeWord: String = "你好小助手",
    val followUpTimeoutSec: Int = 10,
    val partialTranscript: String = "",
    val statusText: String = "未开启语音唤醒",
    val isFollowUp: Boolean = false,
    /** 当前/最近一次语音会话的 id；会话尚未写入数据库时也可能先有值。 */
    val conversationId: String? = null,
    val lastUserText: String? = null,
    val assistantPartial: String = "",
    val notice: String? = null,
    val error: String? = null,
    val asrModelReady: Boolean = false,
    val ttsReady: Boolean? = null,
    val ttsError: String? = null,
    val hasProfile: Boolean = false,
    /** 本轮根据用户文字粗略判断的情绪（本地、不持久化）。 */
    val userEmotion: UserEmotion = UserEmotion.NEUTRAL,
    /** 本轮播报韵律风格。 */
    val speechStyle: SpeechStyle = SpeechStyle.WARM,
    /** 本机 AEC 是否可用（null=尚未初始化）。 */
    val aecAvailable: Boolean? = null,
    /** 当前是否实际启用全双工打断（设置开启且 AEC 可用）。 */
    val fullDuplexActive: Boolean = false,
)

/** 纯 Kotlin 的语音会话规则，便于 JVM 单元测试。 */
object VoiceSessionRules {
    const val FRAME_MS = 32
    /** 停顿多久视为一句话说完（避免说话中短暂停顿被提前截断）。 */
    const val ENDPOINT_SILENCE_MS = 1_200
    /** 单句最长聆听时长，防止无限占用。 */
    const val MAX_UTTERANCE_MS = 30_000
    const val NO_SPEECH_TIMEOUT_MS = 8_000L
    const val EMPTY_RETRY_TIMEOUT_MS = 6_000L
    const val PROMPT_FALLBACK_MS = 8_000L
    /** 唤醒后等待「一口气提问」的宽限时间；期间没有继续说话才播报唤醒回应。 */
    const val WAKE_GRACE_MS = 800L

    /** VAD 能量门限（过滤 AEC 消除后的近零/静音帧，避免 VAD 在静音上误报）。 */
    const val VAD_MIN_PEAK = 0.002f
    /** 能量回退：VAD 未判为人声但连续多帧达到语音级能量时也按人声处理。 */
    const val ENERGY_SPEECH_MIN_PEAK = 0.02f
    const val ENERGY_SPEECH_MIN_RMS = 0.004f
    const val ENERGY_FALLBACK_FRAMES = 3
    /** RECOGNIZING 期间连续多少帧检测到继续说话时，取消本次识别并继续聆听。 */
    const val RECOGNIZING_RESUME_FRAMES = 3
    /** 无语音 / 追问超时到期时，若最近仍有语音活动则延后的时长与最多次数。 */
    const val TIMEOUT_EXTEND_MS = 2_000L
    const val MAX_TIMEOUT_EXTENSIONS = 2
    const val RECENT_VOICE_WINDOW_MS = 1_500L

    private val EXIT_COMMANDS = setOf(
        "退出", "结束", "结束对话", "退出对话", "再见", "再见吧", "拜拜",
        "没事了", "不用了", "关闭", "退下", "不聊了", "取消",
    )

    private const val EXIT_PARTICLES = "啊呀吧呢嘛哦啦哈呗"

    /** 去掉标点和空格、尾部语气词后，整句恰好是退出指令才算退出（避免把「再见是什么意思」误判）。 */
    fun isExitCommand(raw: String): Boolean {
        var normalized = raw.filter { it.isLetterOrDigit() }.lowercase()
        while (normalized.length > 2 && normalized.last() in EXIT_PARTICLES) {
            normalized = normalized.dropLast(1)
        }
        return normalized.isNotEmpty() && normalized.length <= 8 && normalized in EXIT_COMMANDS
    }

    fun shouldEndUtterance(
        hadSpeech: Boolean,
        silenceMs: Int,
        utteranceMs: Int,
        endpointSilenceMs: Int = ENDPOINT_SILENCE_MS,
        maxUtteranceMs: Int = MAX_UTTERANCE_MS,
    ): Boolean {
        if (!hadSpeech) return false
        return silenceMs >= endpointSilenceMs || utteranceMs >= maxUtteranceMs
    }

    fun followUpTimeoutMs(seconds: Int): Long = seconds.coerceIn(5, 30) * 1000L

    fun framePeak(samples: FloatArray): Float {
        var peak = 0f
        for (s in samples) {
            val a = if (s < 0f) -s else s
            if (a > peak) peak = a
        }
        return peak
    }

    fun frameRms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s.toDouble()
        return kotlin.math.sqrt(sum / samples.size).toFloat()
    }

    /** 保守的能量回退判定：只有同时满足较高峰值与 RMS 阈值才视为语音级能量。 */
    fun isEnergeticSpeech(peak: Float, rms: Float): Boolean =
        peak >= ENERGY_SPEECH_MIN_PEAK && rms >= ENERGY_SPEECH_MIN_RMS

    /** 无语音/追问超时到期时，最近仍有语音活动则延后判定（最多延后若干次）。 */
    fun shouldExtendTimeout(hadSpeech: Boolean, hadRecentVoiceActivity: Boolean, extensionsUsed: Int): Boolean =
        !hadSpeech && hadRecentVoiceActivity && extensionsUsed < MAX_TIMEOUT_EXTENSIONS

    fun shouldResumeDuringRecognizing(consecutiveSpeechFrames: Int): Boolean =
        consecutiveSpeechFrames >= RECOGNIZING_RESUME_FRAMES

    fun buildVoiceSystemPrompt(settings: AppSettings): String {
        val parts = listOf(settings.defaultSystemPrompt.trim(), settings.voiceSystemPrompt.trim())
            .filter { it.isNotBlank() }
        return parts.joinToString("\n\n").ifBlank { DEFAULT_VOICE_PROMPT }
    }

    fun statusText(state: VoiceUiState): String = when (state.phase) {
        VoicePhase.OFF -> "未开启语音唤醒"
        VoicePhase.STARTING -> "正在准备语音引擎…"
        VoicePhase.IDLE -> state.notice ?: "说「${state.wakeWord}」唤醒我"
        VoicePhase.LISTENING -> state.notice ?: if (state.isFollowUp) "请继续提问，或说“退出”" else "正在聆听…"
        VoicePhase.RECOGNIZING -> state.notice ?: "正在识别…"
        VoicePhase.THINKING -> "正在思考…"
        VoicePhase.SPEAKING -> state.notice ?: "正在回答…"
        VoicePhase.PAUSED -> state.notice ?: "已暂停：音频被其他应用占用"
        VoicePhase.ERROR -> state.error ?: "语音助手出错"
    }
}
