package com.example.aiassistant.voice

import android.content.Context
import com.example.aiassistant.util.WavFile
import com.example.aiassistant.voice.asr.SherpaAsrEngine
import com.example.aiassistant.voice.audio.AudioFocusHelper
import com.example.aiassistant.voice.kws.SherpaWakeWordEngine
import com.example.aiassistant.voice.kws.TokenResult
import com.example.aiassistant.voice.kws.WakeWordPhraseParser
import com.example.aiassistant.voice.model.SpeechModelManager
import com.example.aiassistant.voice.tts.SpeechSynthesizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

data class SelfCheckItem(
    val name: String,
    val ok: Boolean,
    val detail: String,
)

/** 真机上的语音引擎自检：喂样例 WAV 验证唤醒词模型与识别模型，再测试系统 TTS。 */
class VoiceSelfCheck(
    private val context: Context,
    private val modelManager: SpeechModelManager,
    private val parser: WakeWordPhraseParser,
) {
    suspend fun run(): List<SelfCheckItem> = withContext(Dispatchers.IO) {
        val items = ArrayList<SelfCheckItem>()
        try {
            modelManager.ensureBundledModels()
        } catch (e: Exception) {
            items += SelfCheckItem("语音模型文件", false, "准备内置模型失败：${e.message}")
            return@withContext items
        }
        items += checkKws()
        items += checkAsr()
        items += checkTts()
        items
    }

    private fun checkKws(): SelfCheckItem {
        return try {
            // 模型自带 test_wavs/3.wav 对应「文森特卡索」（已在桌面用同一套 sherpa-onnx 配置验证）
            val phrase = "文森特卡索"
            val draft = when (val d = parser.buildDraft(phrase)) {
                is com.example.aiassistant.voice.kws.DraftResult.Ok -> d.draft
                is com.example.aiassistant.voice.kws.DraftResult.Error -> return SelfCheckItem("唤醒词引擎", false, d.message)
            }
            val tokens = when (val t = parser.tokensFor(draft)) {
                is TokenResult.Ok -> t
                is TokenResult.Error -> return SelfCheckItem("唤醒词引擎", false, t.message)
            }
            val kwFile = modelManager.writeSelfCheckKeywordsFile(tokens.keywordLine)
            val wavFile = modelManager.kwsTestWav()
            if (!wavFile.isFile) return SelfCheckItem("唤醒词引擎", false, "找不到唤醒测试音频")
            val wav = WavFile.read(wavFile)
            if (wav.sampleRate != 16000) return SelfCheckItem("唤醒词引擎", false, "测试音频采样率不是 16kHz")
            val engine = SherpaWakeWordEngine(modelManager.kwsPaths(), kwFile)
            try {
                var triggered: String? = null
                var offset = 0
                while (offset < wav.samples.size && triggered == null) {
                    val end = minOf(offset + 512, wav.samples.size)
                    val chunk = wav.samples.copyOfRange(offset, end)
                    if (chunk.size == 512) {
                        triggered = engine.accept(chunk)
                    }
                    offset = end
                }
                if (triggered != null) {
                    SelfCheckItem("唤醒词引擎", true, "离线唤醒词检测正常（测试词：$phrase）")
                } else {
                    SelfCheckItem("唤醒词引擎", false, "模型已加载，但测试音频未触发唤醒词（真机效果以实际朗读为准）")
                }
            } finally {
                engine.close()
            }
        } catch (e: Throwable) {
            SelfCheckItem("唤醒词引擎", false, "测试失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun checkAsr(): SelfCheckItem {
        val paths = modelManager.asrPaths()
            ?: return SelfCheckItem("语音识别引擎", false, "尚未下载或导入语音识别模型")
        return try {
            val wavFile = modelManager.asrTestWav()
            if (!wavFile.isFile) return SelfCheckItem("语音识别引擎", false, "找不到识别测试音频")
            val wav = WavFile.read(wavFile)
            if (wav.sampleRate != 16000) return SelfCheckItem("语音识别引擎", false, "测试音频采样率不是 16kHz")
            val engine = SherpaAsrEngine(paths)
            try {
                engine.start()
                var offset = 0
                while (offset < wav.samples.size) {
                    val end = minOf(offset + 512, wav.samples.size)
                    val chunk = wav.samples.copyOfRange(offset, end)
                    engine.accept(chunk)
                    offset = end
                }
                val text = engine.finish().trim()
                if (text.isNotEmpty()) {
                    SelfCheckItem("语音识别引擎", true, "离线识别正常，样例结果：${text.take(40)}")
                } else {
                    SelfCheckItem("语音识别引擎", false, "模型已加载，但样例音频识别结果为空")
                }
            } finally {
                engine.close()
            }
        } catch (e: Throwable) {
            SelfCheckItem("语音识别引擎", false, "测试失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun checkTts(): SelfCheckItem {
        val focus = AudioFocusHelper(context, onFocusLost = {}, onFocusGained = {})
        focus.request()
        val synth = SpeechSynthesizer(context)
        val done = CompletableDeferred<Pair<Boolean, String>>()
        synth.listener = object : SpeechSynthesizer.Listener {
            override fun onTtsReady(ok: Boolean, message: String?) {
                if (!ok) {
                    done.complete(false to (message ?: "TTS 初始化失败"))
                    return
                }
                synth.speak("语音播报自检正常")
                synth.streamFinished()
            }

            override fun onTtsAllDone() {
                done.complete(true to "系统语音播报正常")
            }

            override fun onTtsError(message: String) {
                done.complete(false to message)
            }
        }
        return try {
            synth.initialize(1.0f)
            val result = withTimeoutOrNull(12_000) { done.await() }
            if (result == null) {
                SelfCheckItem("语音播报", false, "系统 TTS 初始化或播报超时")
            } else {
                SelfCheckItem("语音播报", result.first, result.second)
            }
        } finally {
            synth.shutdown()
            focus.abandon()
        }
    }
}
