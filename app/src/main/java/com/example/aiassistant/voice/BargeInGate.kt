package com.example.aiassistant.voice

/**
 * 全双工打断判定的纯逻辑（不发散到 Android）：
 * - 每个 32ms 帧在 THINKING/SPEAKING 阶段调用 onFrame
 * - 维护约 2s 的 pre-roll 历史帧，首次检测到人声时把 pre-roll + 当前帧记为候选
 * - 连续人声达到门槛（思考中 / TTS 未实际播放：约 224ms；TTS 正在播报：约 500ms）即触发
 * - 容忍少量 VAD 抖动（默认 2 帧，约 64ms）；抖动过长则取消候选
 * - 触发时返回候选期间全部帧（pre-roll + 用户语音），保证首字不丢
 */
class BargeInGate(
    private val frameMs: Int = 32,
    private val preRollFrames: Int = 8,
    private val thinkingTriggerMs: Int = 224,
    private val speakingTriggerMs: Int = 500,
    private val maxGapFrames: Int = 2,
) {
    data class Result(
        val triggered: Boolean = false,
        val frames: List<FloatArray> = emptyList(),
        val candidateActive: Boolean = false,
    )

    private val history = ArrayDeque<FloatArray>()
    private val candidate = ArrayList<FloatArray>()
    private var active = false
    private var speechMs = 0
    private var gapFrames = 0

    val isCandidateActive: Boolean get() = active

    /**
     * @param thinking 当前是否处于 THINKING（此时通常没有 TTS 播放）
     * @param ttsPlaying TTS 是否真的在播报（由 SpeechSynthesizer 的 onStart/onDone 状态驱动）
     */
    fun onFrame(frame: FloatArray, isSpeech: Boolean, thinking: Boolean, ttsPlaying: Boolean): Result {
        if (!active) {
            if (isSpeech) {
                active = true
                speechMs = frameMs
                gapFrames = 0
                candidate.clear()
                candidate.addAll(history.takeLast(preRollFrames))
                candidate.add(frame)
                pushHistory(frame)
                if (speechMs >= triggerMs(thinking, ttsPlaying)) {
                    return trigger()
                }
                return Result(candidateActive = true)
            }
            pushHistory(frame)
            return Result()
        }

        candidate.add(frame)
        pushHistory(frame)
        if (isSpeech) {
            speechMs += frameMs
            gapFrames = 0
        } else {
            gapFrames += 1
            if (gapFrames > maxGapFrames) {
                reset()
                return Result()
            }
        }
        if (speechMs >= triggerMs(thinking, ttsPlaying)) {
            return trigger()
        }
        return Result(candidateActive = true)
    }

    fun reset() {
        history.clear()
        candidate.clear()
        active = false
        speechMs = 0
        gapFrames = 0
    }

    private fun triggerMs(thinking: Boolean, ttsPlaying: Boolean): Int =
        if (thinking || !ttsPlaying) thinkingTriggerMs else speakingTriggerMs

    private fun trigger(): Result {
        val frames = candidate.toList()
        reset()
        return Result(triggered = true, frames = frames, candidateActive = false)
    }

    private fun pushHistory(frame: FloatArray) {
        if (preRollFrames <= 0) return
        history.addLast(frame)
        while (history.size > preRollFrames) history.removeFirst()
    }
}
