package com.example.aiassistant.voice.asr

import com.example.aiassistant.voice.model.AsrModelPaths
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig

/**
 * 封装 sherpa-onnx 离线整句识别（FireRedASR2 CTC：普通话 + 四川话等方言 + 英语）。
 * 非流式：LISTENING 阶段累积 16kHz 单声道采样；句末 [snapshot] 取出音频并在后台 [decodeSamples] 整句解码。
 * 缓冲与解码使用独立锁：解码进行期间仍可继续向缓冲写入（用于识别期间继续说话/回声校验）。
 */
class SherpaAsrEngine(
    paths: AsrModelPaths,
    numThreads: Int = 2,
) : AutoCloseable {
    private val recognizer: OfflineRecognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                fireRedAsrCtc = OfflineFireRedAsrCtcModelConfig(model = paths.model),
                tokens = paths.tokens,
                numThreads = numThreads,
                provider = "cpu",
                modelType = "",
                debug = false,
            ),
            decodingMethod = "greedy_search",
        ),
    )
    private val buffer: FloatArray = FloatArray(SAMPLE_RATE * MAX_SECONDS)
    private var length: Int = 0
    private val bufferLock = Any()
    private val decodeLock = Any()

    fun start() {
        synchronized(bufferLock) { length = 0 }
    }

    /** 仅把音频追加到整句缓冲（不产生中间结果）。 */
    fun accept(samples: FloatArray) {
        if (samples.isEmpty()) return
        synchronized(bufferLock) {
            val capacity = buffer.size
            if (length >= capacity) return
            val take = minOf(samples.size, capacity - length)
            System.arraycopy(samples, 0, buffer, length, take)
            length += take
        }
    }

    /** 取出当前缓冲的音频快照并清空缓冲；没有音频时返回空数组。 */
    fun snapshot(): FloatArray = synchronized(bufferLock) {
        if (length == 0) return FloatArray(0)
        val out = buffer.copyOf(length)
        length = 0
        out
    }

    /** 对当前缓冲全部音频做离线识别（兼容自检等同步调用）。 */
    fun finish(): String = decodeSamples(snapshot())

    /** 对任意整句采样做离线识别；不读写内部录音缓冲，可安全用于后台解码/唤醒确认。 */
    fun decodeSamples(samples: FloatArray): String {
        if (samples.isEmpty()) return ""
        synchronized(decodeLock) {
            val stream = recognizer.createStream()
            return try {
                stream.acceptWaveform(samples, SAMPLE_RATE)
                recognizer.decode(stream)
                sanitizeResult(recognizer.getResult(stream).text)
            } finally {
                runCatching { stream.release() }
            }
        }
    }

    fun cancel() {
        synchronized(bufferLock) { length = 0 }
    }

    override fun close() {
        synchronized(bufferLock) { length = 0 }
        synchronized(decodeLock) { runCatching { recognizer.release() } }
    }

    /** 离线模型在静音/噪声上可能输出 <sil>、<unk> 等特殊词元；剥离后为空则视为没听清。 */
    private fun sanitizeResult(raw: String): String =
        raw.replace(Regex("<[^<>]{0,20}>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_SECONDS = 34
    }
}
