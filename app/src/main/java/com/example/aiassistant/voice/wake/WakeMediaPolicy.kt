package com.example.aiassistant.voice.wake

/** 唤醒词 KWS 参数：媒体播放时使用更灵敏的配置，安静环境保持低误触发。 */
data class WakeTuning(
    val keywordsThreshold: Float,
    val keywordsScore: Float,
    val maxActivePaths: Int,
)

/**
 * 其他音频播放时的唤醒策略（纯 Kotlin）：
 * - KWS 使用更灵敏的 tuning；
 * - KWS 命中后还需用离线 ASR 对候选音频做一次唤醒词确认，避免音乐歌词等误唤醒。
 */
object WakeMediaPolicy {
    val NORMAL = WakeTuning(keywordsThreshold = 0.25f, keywordsScore = 1.5f, maxActivePaths = 4)
    val MEDIA = WakeTuning(keywordsThreshold = 0.15f, keywordsScore = 2.0f, maxActivePaths = 8)

    /** 媒体播放时唤醒候选最多缓存的帧数（约 3 秒，含预卷）。 */
    const val CONFIRM_MAX_FRAMES = 96
    /** 候选确认失败后的冷却时间，避免在同一段音乐上反复触发。 */
    const val REJECT_COOLDOWN_MS = 1_500L
    /** IDLE 预卷环帧数（约 2 秒），用于媒体唤醒确认与唤醒后回填首字。 */
    const val IDLE_PRE_ROLL_FRAMES = 64

    fun tuningFor(otherAudioPlaying: Boolean): WakeTuning = if (otherAudioPlaying) MEDIA else NORMAL

    fun normalize(text: String): String = text.filter { it.isLetterOrDigit() }.lowercase()

    /**
     * 确认离线 ASR 转写中是否包含唤醒词：
     * 完整唤醒词命中，或（唤醒词以「你好」开头时）去掉「你好」后的核心词命中。
     */
    fun matchesWakeWord(transcript: String, wakeWord: String): Boolean {
        val text = normalize(transcript)
        val wake = normalize(wakeWord)
        if (text.isEmpty() || wake.isEmpty()) return false
        if (text.contains(wake)) return true
        if (wake.startsWith("你好") && wake.length > 3) {
            val core = wake.removePrefix("你好")
            if (core.length >= 2 && text.contains(core)) return true
        }
        return false
    }
}
