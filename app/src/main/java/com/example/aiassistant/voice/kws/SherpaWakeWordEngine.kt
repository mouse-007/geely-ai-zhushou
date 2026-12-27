package com.example.aiassistant.voice.kws

import com.example.aiassistant.voice.model.KwsModelPaths
import com.example.aiassistant.voice.wake.WakeMediaPolicy
import com.example.aiassistant.voice.wake.WakeTuning
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/** 封装 sherpa-onnx 离线关键词检测器；每次 accept 传入 512 个 16kHz 单声道采样。 */
class SherpaWakeWordEngine(
    private val paths: KwsModelPaths,
    keywordsFile: File,
    private var tuning: WakeTuning = WakeMediaPolicy.NORMAL,
) : AutoCloseable {
    private var spotter: KeywordSpotter = createSpotter(paths, keywordsFile, tuning)
    private var stream: OnlineStream = spotter.createStream()

    @Synchronized
    fun accept(samples: FloatArray): String? {
        if (samples.isEmpty()) return null
        stream.acceptWaveform(samples, SAMPLE_RATE)
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
        }
        val result = spotter.getResult(stream)
        val keyword = result.keyword.trim()
        if (keyword.isNotEmpty()) {
            spotter.reset(stream)
            return keyword
        }
        return null
    }

    @Synchronized
    fun reset() {
        runCatching { spotter.reset(stream) }
    }

    /** 更换唤醒词或切换灵敏度后重建检测器（词表文件必须已更新）。 */
    @Synchronized
    fun reload(keywordsFile: File, newTuning: WakeTuning = WakeMediaPolicy.NORMAL) {
        val oldSpotter = spotter
        val oldStream = stream
        tuning = newTuning
        spotter = createSpotter(paths, keywordsFile, newTuning)
        stream = spotter.createStream()
        runCatching { oldStream.release() }
        runCatching { oldSpotter.release() }
    }

    @Synchronized
    override fun close() {
        runCatching { stream.release() }
        runCatching { spotter.release() }
    }

    companion object {
        const val SAMPLE_RATE = 16000

        fun createSpotter(
            paths: KwsModelPaths,
            keywordsFile: File,
            tuning: WakeTuning = WakeMediaPolicy.NORMAL,
        ): KeywordSpotter {
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = paths.encoder,
                        decoder = paths.decoder,
                        joiner = paths.joiner,
                    ),
                    tokens = paths.tokens,
                    numThreads = 1,
                    provider = "cpu",
                    // 官方文档中该 KWS 模型的 model_type 为空；填 zipformer2 会导致模型能加载但永远不触发
                    modelType = "",
                    debug = false,
                ),
                maxActivePaths = tuning.maxActivePaths,
                keywordsFile = keywordsFile.absolutePath,
                keywordsScore = tuning.keywordsScore,
                keywordsThreshold = tuning.keywordsThreshold,
                numTrailingBlanks = 2,
            )
            return KeywordSpotter(config = config)
        }
    }
}
