package com.example.aiassistant.voice.asr

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlin.math.abs

/**
 * 封装 Silero VAD；每次传入 512 个 16kHz 单声道采样，返回这一帧是否有人声。
 * [minSpeechPeak] 为可选的帧能量门限（0 表示不启用）：低于该峰值的近零/静音帧一律不算人声，
 * 用于全双工打断判定，避免播报期间回声被消除后的静音帧被误判。
 */
class VadSegmenter(
    modelPath: String,
    threshold: Float = 0.5f,
    private val minSpeechPeak: Float = 0f,
) : AutoCloseable {
    private val vad: Vad = Vad(
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = modelPath,
                threshold = threshold,
                minSilenceDuration = 0.25f,
                minSpeechDuration = 0.25f,
                windowSize = WINDOW_SAMPLES,
                maxSpeechDuration = 15.0f,
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
            debug = false,
        ),
    )

    @Synchronized
    fun isSpeech(samples: FloatArray): Boolean {
        if (samples.isEmpty()) return false
        vad.acceptWaveform(samples)
        if (minSpeechPeak > 0f) {
            var peak = 0f
            for (s in samples) {
                val a = abs(s)
                if (a > peak) peak = a
            }
            if (peak < minSpeechPeak) return false
        }
        return vad.isSpeechDetected()
    }

    @Synchronized
    fun reset() {
        runCatching { vad.reset() }
    }

    @Synchronized
    override fun close() {
        runCatching { vad.release() }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val WINDOW_SAMPLES = 512
    }
}
