package com.example.aiassistant.voice.tts

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.aiassistant.voice.SpeechStyle
import java.util.Locale

/**
 * 系统 TTS 封装：支持按句入队、逐句播报、整轮播完回调、打断与语速设置。
 * 所有公开方法都可在任意线程调用，内部统一切到主线程；回调在主线程触发。
 */
class SpeechSynthesizer(context: Context) {
    interface Listener {
        fun onTtsReady(ok: Boolean, message: String?)
        fun onTtsAllDone()
        fun onTtsError(message: String)
        /** 真实播报状态（onStart/onDone 驱动），用于全双工打断判定。 */
        fun onTtsPlaybackChanged(playing: Boolean) {}
        /** 某一句开始播报（index 为本轮句序号，从 0 开始），用于打断后计算续播位置。 */
        fun onTtsUtteranceStarted(index: Int) {}
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var initInProgress = false
    private var initFailed: String? = null
    private var desiredRate = 1.0f

    @Volatile
    var listener: Listener? = null

    private val pending = ArrayDeque<Pair<String, SpeechStyle>>()
    private var turnGeneration = 0
    private var utteranceSeq = 0
    private var enqueued = 0
    private var completed = 0
    private var speakingCount = 0
    private var playbackNotified = false
    private var streamFinished = false
    private var allDoneNotified = false
    private var errorNotified = false
    private val activeUtterances = HashSet<Int>()
    private val finishedUtterances = HashSet<Int>()

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            main.post {
                val key = parseUtteranceId(utteranceId) ?: return@post
                if (key.first != turnGeneration) return@post
                val index = key.second
                if (activeUtterances.add(index)) {
                    speakingCount++
                    notifyPlayback(true)
                }
                listener?.onTtsUtteranceStarted(index)
            }
        }

        override fun onDone(utteranceId: String?) {
            main.post {
                val key = parseUtteranceId(utteranceId) ?: return@post
                if (key.first != turnGeneration) return@post
                val index = key.second
                if (activeUtterances.remove(index)) {
                    speakingCount = (speakingCount - 1).coerceAtLeast(0)
                    if (speakingCount == 0) notifyPlayback(false)
                }
                if (finishedUtterances.add(index)) {
                    completed++
                    checkCompletion()
                }
            }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            main.post {
                val key = parseUtteranceId(utteranceId) ?: return@post
                if (key.first != turnGeneration) return@post
                if (activeUtterances.remove(key.second)) {
                    speakingCount = (speakingCount - 1).coerceAtLeast(0)
                    if (speakingCount == 0) notifyPlayback(false)
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            handleUtteranceError(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            handleUtteranceError(utteranceId)
        }
    }

    /**
     * 单句播报失败不终止整轮：把该句按完成处理并继续播放队列中剩余句子，
     * 全部结束后仍正常触发 onTtsAllDone（只有初始化失败才是致命错误）。
     */
    private fun handleUtteranceError(utteranceId: String?) {
        main.post {
            val key = parseUtteranceId(utteranceId) ?: return@post
            if (key.first != turnGeneration) return@post
            val index = key.second
            if (activeUtterances.remove(index)) {
                speakingCount = (speakingCount - 1).coerceAtLeast(0)
                if (speakingCount == 0) notifyPlayback(false)
            }
            if (finishedUtterances.add(index)) {
                completed++
                checkCompletion()
            }
        }
    }

    private fun notifyPlayback(playing: Boolean) {
        if (playbackNotified == playing) return
        playbackNotified = playing
        listener?.onTtsPlaybackChanged(playing)
    }

    private fun resetPlaybackState() {
        speakingCount = 0
        if (playbackNotified) {
            playbackNotified = false
            listener?.onTtsPlaybackChanged(false)
        }
    }

    fun initialize(rate: Float = desiredRate) {
        main.post {
            desiredRate = rate.coerceIn(0.5f, 2.0f)
            if (ready) {
                tts?.setSpeechRate(desiredRate)
                return@post
            }
            if (initInProgress) return@post
            if (initFailed != null) {
                runCatching { tts?.shutdown() }
                tts = null
                initFailed = null
            }
            startInit()
        }
    }

    private fun startInit() {
        initInProgress = true
        val engine = TextToSpeech(appContext) { status ->
            main.post { handleInit(status) }
        }
        tts = engine
    }

    private fun handleInit(status: Int) {
        initInProgress = false
        if (status != TextToSpeech.SUCCESS) {
            failInit("语音播报初始化失败（错误码 $status），请确认系统文字转语音服务可用")
            return
        }
        val engine = tts ?: run {
            failInit("语音播报初始化失败")
            return
        }
        engine.setOnUtteranceProgressListener(progressListener)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        runCatching { engine.setAudioAttributes(attrs) }
        var lang = runCatching { engine.setLanguage(Locale.SIMPLIFIED_CHINESE) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (lang < TextToSpeech.LANG_AVAILABLE) {
            lang = runCatching { engine.setLanguage(Locale.CHINA) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        }
        if (lang < TextToSpeech.LANG_AVAILABLE) {
            failInit("未找到中文语音播报引擎，请在系统设置中安装或启用文字转语音服务")
            return
        }
        engine.setSpeechRate(desiredRate)
        ready = true
        initFailed = null
        listener?.onTtsReady(true, null)
        while (pending.isNotEmpty()) {
            val item = pending.removeFirst()
            enqueue(item.first, item.second)
        }
        checkCompletion()
    }

    private fun failInit(message: String) {
        ready = false
        initFailed = message
        listener?.onTtsReady(false, message)
        notifyErrorOnce(message)
    }

    /** 开始新一轮回答：重置计数并停止可能残留的播报。 */
    fun beginTurn() {
        main.post {
            turnGeneration++
            utteranceSeq = 0
            pending.clear()
            enqueued = 0
            completed = 0
            streamFinished = false
            allDoneNotified = false
            errorNotified = false
            activeUtterances.clear()
            finishedUtterances.clear()
            resetPlaybackState()
            runCatching { tts?.stop() }
        }
    }

    fun speak(text: String, style: SpeechStyle = SpeechStyle.WARM) {
        if (text.isBlank()) return
        main.post {
            initFailed?.let { notifyErrorOnce(it); return@post }
            if (!ready) {
                pending.add(text to style)
                return@post
            }
            enqueue(text, style)
        }
    }

    /** 告知本轮 LLM 已输出完；等所有已入队的句子播完后回调 onTtsAllDone。 */
    fun streamFinished() {
        main.post {
            streamFinished = true
            initFailed?.let { notifyErrorOnce(it); return@post }
            checkCompletion()
        }
    }

    fun stop() {
        main.post {
            turnGeneration++
            pending.clear()
            enqueued = 0
            completed = 0
            streamFinished = false
            allDoneNotified = false
            errorNotified = false
            activeUtterances.clear()
            finishedUtterances.clear()
            resetPlaybackState()
            runCatching { tts?.stop() }
        }
    }

    fun setRate(rate: Float) {
        main.post {
            desiredRate = rate.coerceIn(0.5f, 2.0f)
            if (ready) runCatching { tts?.setSpeechRate(desiredRate) }
        }
    }

    fun shutdown() {
        main.post {
            turnGeneration++
            pending.clear()
            streamFinished = false
            ready = false
            initInProgress = false
            initFailed = null
            activeUtterances.clear()
            finishedUtterances.clear()
            resetPlaybackState()
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
        }
    }

    private fun enqueue(text: String, style: SpeechStyle) {
        val engine = tts ?: return
        if (!ready) {
            pending.add(text to style)
            return
        }
        val id = "t${turnGeneration}_u${utteranceSeq++}"
        // 系统 TTS 的情绪韵律：逐句语速/音高参数（隐藏的 Bundle 键 "rate"/"pitch"，
        // 系统 TTS 服务会读取；不支持的引擎会退回基础语速，不影响播报）
        val params = Bundle().apply {
            putFloat(
                KEY_PARAM_RATE,
                (desiredRate * style.rateFactor).coerceIn(0.5f, 2.0f),
            )
            putFloat(
                KEY_PARAM_PITCH,
                style.pitchFactor.coerceIn(0.5f, 2.0f),
            )
        }
        val result = runCatching { engine.speak(text, TextToSpeech.QUEUE_ADD, params, id) }
            .getOrDefault(TextToSpeech.ERROR)
        if (result == TextToSpeech.SUCCESS) {
            enqueued++
        } else {
            // 单句启动失败不终止整轮；跳过该句，剩余队列继续播报
            main.post { checkCompletion() }
        }
    }

    private fun checkCompletion() {
        if (!ready || !streamFinished || allDoneNotified || initFailed != null) return
        if (pending.isNotEmpty()) return
        if (enqueued == completed) {
            allDoneNotified = true
            listener?.onTtsAllDone()
        }
    }

    private fun notifyErrorOnce(message: String) {
        if (errorNotified) return
        errorNotified = true
        listener?.onTtsError(message)
    }

    /** 解析 "t<turn>_u<index>"；返回 (turn, sentenceIndex)。 */
    private fun parseUtteranceId(utteranceId: String?): Pair<Int, Int>? {
        val id = utteranceId ?: return null
        if (!id.startsWith("t")) return null
        val sep = id.indexOf("_u")
        if (sep <= 1) return null
        val turn = id.substring(1, sep).toIntOrNull() ?: return null
        val index = id.substring(sep + 2).toIntOrNull() ?: return null
        return turn to index
    }

    private companion object {
        // 框架 TextToSpeech 逐句参数键（SDK 未公开，AOSP TextToSpeechService 读取）
        const val KEY_PARAM_RATE = "rate"
        const val KEY_PARAM_PITCH = "pitch"
    }
}
