package com.example.aiassistant.voice

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.util.Log
import com.example.aiassistant.BuildConfig
import com.example.aiassistant.data.repository.ChatRepository
import com.example.aiassistant.data.repository.SendResult
import com.example.aiassistant.data.settings.SettingsRepository
import com.example.aiassistant.device.DeviceActionService
import com.example.aiassistant.device.DeviceCommand
import com.example.aiassistant.device.DeviceCommandExtraction
import com.example.aiassistant.device.DeviceCommandParser
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.ConversationSource
import com.example.aiassistant.domain.model.DEFAULT_WAKE_WORD
import com.example.aiassistant.domain.model.MessageSource
import com.example.aiassistant.domain.model.WakeWord
import com.example.aiassistant.voice.asr.SherpaAsrEngine
import com.example.aiassistant.voice.asr.VadSegmenter
import com.example.aiassistant.voice.audio.AudioCapture
import com.example.aiassistant.voice.audio.AudioFocusHelper
import com.example.aiassistant.voice.kws.SherpaWakeWordEngine
import com.example.aiassistant.voice.kws.TokenResult
import com.example.aiassistant.voice.kws.WakeWordPhraseParser
import com.example.aiassistant.voice.model.SpeechModelManager
import com.example.aiassistant.voice.tts.SentenceChunker
import com.example.aiassistant.voice.tts.SpeechSynthesizer
import com.example.aiassistant.voice.wake.WakeMediaPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 语音会话控制器：离线唤醒 → 聆听（VAD + 音频累积）→ 离线整句识别（FireRedASR2 CTC，普通话/四川话）
 * → LLM 流式回答 → 系统 TTS 逐句播报（带情绪韵律）→ 自动连续聆听。
 * 支持全双工语音打断（AEC + bargeVad + pre-roll，设置可关），所有状态与 sherpa 引擎调用串行在 audioExecutor 线程。
 */
class VoiceSessionController(
    private val context: Context,
    private val appScope: CoroutineScope,
    private val settingsRepository: SettingsRepository,
    private val chatRepository: ChatRepository,
    private val modelManager: SpeechModelManager,
    private val parser: WakeWordPhraseParser,
    private val deviceActionService: DeviceActionService,
) {
    private val audioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "voice-session").apply { isDaemon = false }
    }
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "voice-timer").apply { isDaemon = true }
    }

    private val _uiState = MutableStateFlow(VoiceUiState())
    val uiState: StateFlow<VoiceUiState> = _uiState.asStateFlow()

    @Volatile
    private var serviceActive = false
    @Volatile
    private var running = false
    @Volatile
    private var audioReadRunning = false

    private var cachedSettings: AppSettings? = null
    private var lastTtsRate: Float = 1.0f

    private var wakeEngine: SherpaWakeWordEngine? = null
    private var vad: VadSegmenter? = null
    private var bargeVad: VadSegmenter? = null
    private var asrEngine: SherpaAsrEngine? = null
    private var asrLoading = false
    private var asrLoadError: String? = null
    private var asrNeedsReload = false
    private var tts: SpeechSynthesizer? = null
    private var audioCapture: AudioCapture? = null
    private var audioFocus: AudioFocusHelper? = null
    private var audioManager: AudioManager? = null
    private var savedAudioMode: Int? = null
    private var toneGenerator: ToneGenerator? = null
    private var audioReader: Thread? = null

    private var settingsJob: Job? = null
    private var chatJob: Job? = null

    private var loadedWakeSignature: String? = null
    private var loadedWakeWord: WakeWord? = null

    private var sessionConversationId: String? = null
    private var hadSpeech = false
    private var utteranceMs = 0
    private var silenceMs = 0
    /** 新聆听开始后忽略前若干帧的 VAD 结果（避开唤醒词/TTS 尾音与回声残留），音频仍写入识别缓冲。 */
    private var listenIgnoreFrames = 0
    /** IDLE 期间最近若干帧音频，唤醒时回填到识别缓冲，避免 KWS 解码延迟吞掉「一口气提问」的开头。 */
    private val wakePreRoll = ArrayDeque<FloatArray>()
    /** 本次唤醒后的第一句识别结果需要剥离前缀里的唤醒词（来自回填的 pre-roll）。 */
    private var wakeStripPending = false
    private var followUpListening = false
    private var wasFollowUpForRecognition = false

    private var llmTurnGen = 0
    private var anySpeechEnqueued = false
    private var endAfterSpeech = false
    private var promptOnly = false
    /** 正在播报唤醒回应（播完进入正常聆听，而不是像 promptOnly 那样回待唤醒）。 */
    private var wakeReplyInProgress = false
    /** 语音设备指令确认语播完后要执行的动作（调起音乐 App/高德）。 */
    private var postSpeechAction: (() -> Unit)? = null
    private val deviceCommandParser = DeviceCommandParser()
    private val chunker = SentenceChunker()

    // 全双工打断 / 情绪韵律相关状态
    private var fullDuplexActive = false
    private var ttsPlaying = false
    private val bargeGate = BargeInGate()
    private val emotionDetector = UserEmotionDetector()
    private var currentEmotion: EmotionDetection = EmotionDetection()
    private var lastSpeechStyle: SpeechStyle = SpeechStyle.WARM
    private var ttsTextWindow = ""
    private var bargeEchoWindow = ""
    private var utteranceFromBargeIn = false
    private var asrJob: Job? = null
    private var asrGeneration = 0

    // 其他音频播放检测与媒体播放时的唤醒确认（KWS 候选 → 离线 ASR 确认）
    private var otherAudioPlaying = false
    private var mediaCheckCounter = 0
    private var wakeKeywordLine = ""
    private var wakeTuningMedia = false
    private var wakeVerifyJob: Job? = null
    private var wakeVerifyGen = 0
    private var wakeVerifyFrames = ArrayList<FloatArray>()
    private var wakeVerifyInProgress = false
    private var wakeRejectCooldownUntil = 0L

    // 聆听缓冲 / 能量回退 / 超时保护 / 识别期间续说
    private val listenPreRoll = ArrayDeque<FloatArray>()
    private var speechBufferStarted = false
    private var energySpeechFrames = 0
    private var frameCounter = 0L
    private var lastVoiceActivityFrame = -1L
    private var timeoutExtensions = 0
    private val recExtraFrames = ArrayList<FloatArray>()
    private var recSpeechFrames = 0
    private var recFollowUp = false
    private var recFromBarge = false
    private var recUtteranceMs = 0
    private var recognizingSnapshot: FloatArray = FloatArray(0)

    // TTS 完整播放 / 误打断续播现场
    private val turnSentences = ArrayList<String>()
    private var ttsCurrentIndex = 0
    private var bargeInterruptedSentences: List<String>? = null
    private var bargeInterruptedEndAfter = false
    private var bargeInterruptedPostAction: (() -> Unit)? = null
    private var bargeInterruptedPromptOnly = false
    private var bargeInterruptedWakeReply = false
    private var bargeInterruptedNotice: String? = null
    private var bargeInterruptedFromSpeak = false

    private enum class TimerKind { NO_SPEECH, FOLLOW_UP, PROMPT, WAKE_GRACE }

    private var timerSeq = 0L
    private var activeTimer: ScheduledFuture<*>? = null

    // ---------- 对外控制 ----------

    fun start() {
        if (serviceActive) return
        serviceActive = true
        running = false
        audioExecutor.execute {
            updateState {
                it.copy(
                    phase = VoicePhase.STARTING,
                    notice = null,
                    error = null,
                    partialTranscript = "",
                    isFollowUp = false,
                    ttsReady = null,
                    ttsError = null,
                )
            }
        }
        appScope.launch {
            try {
                modelManager.ensureBundledModels()
                audioExecutor.execute { initEngines() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                audioExecutor.execute { setFatalError("语音模型准备失败：${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun stop() {
        audioExecutor.execute { stopInternal() }
    }

    fun interrupt() {
        audioExecutor.execute { if (serviceActive) handleInterrupt() }
    }

    fun resume() {
        audioExecutor.execute { if (serviceActive) handleResume() }
    }

    /** 用户点「新对话」时调用：结束当前语音会话（取消生成/播报）但保持语音唤醒服务运行。 */
    fun cancelSession() {
        audioExecutor.execute {
            if (!serviceActive) return@execute
            if (_uiState.value.phase == VoicePhase.OFF || _uiState.value.phase == VoicePhase.IDLE) {
                // 没有进行中的语音会话时，也清掉可能残留的空会话
                sessionConversationId?.let { chatRepository.discardSessionIfEmpty(it); sessionConversationId = null }
                return@execute
            }
            endSessionToIdle()
        }
    }

    /** 用户在设置页下载/导入/删除了 ASR 模型后调用。 */
    fun onSpeechModelsChanged() {
        audioExecutor.execute {
            if (!serviceActive) return@execute
            asrNeedsReload = true
            val phase = _uiState.value.phase
            if (phase == VoicePhase.IDLE || phase == VoicePhase.ERROR) {
                applyAsrReload()
            } else {
                updateState { it.copy(notice = "语音识别模型将在本轮对话结束后更新") }
            }
        }
    }

    // ---------- 初始化 / 清理 ----------

    private fun initEngines() {
        if (!serviceActive) return
        try {
            val settings = runBlocking { settingsRepository.settings.first() }
            cachedSettings = settings
            lastTtsRate = settings.ttsRate
            val word = settings.activeWakeWord()
            updateState {
                it.copy(
                    wakeWord = word.text,
                    followUpTimeoutSec = settings.followUpTimeoutSec,
                    hasProfile = settings.effectiveProfile(null) != null,
                )
            }
            val resolved = resolveKeyword(word) ?: throw IllegalStateException("唤醒词无法转换为模型词元")
            val keywordFile = modelManager.writeKeywordsFile(resolved.second)
            loadedWakeSignature = signature(resolved.first)
            loadedWakeWord = resolved.first
            wakeKeywordLine = resolved.second
            wakeEngine = SherpaWakeWordEngine(modelManager.kwsPaths(), keywordFile)
            vad = VadSegmenter(modelManager.vadPath(), threshold = 0.4f, minSpeechPeak = VOICE_MIN_PEAK)
            // 全双工打断用更保守的 VAD，并加能量门限：忽略 AEC 消除后残留的近零/静音帧
            bargeVad = VadSegmenter(modelManager.vadPath(), threshold = 0.68f, minSpeechPeak = VOICE_MIN_PEAK)
            audioManager = context.getSystemService(AudioManager::class.java)
            toneGenerator = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 55) }.getOrNull()
            audioFocus = AudioFocusHelper(
                context = context,
                onFocusLost = { permanent -> audioExecutor.execute { handleFocusLost(permanent) } },
                onFocusGained = { audioExecutor.execute { handleFocusGained() } },
            )
            tts = SpeechSynthesizer(context).also { synth ->
                synth.listener = object : SpeechSynthesizer.Listener {
                    override fun onTtsReady(ok: Boolean, message: String?) {
                        audioExecutor.execute { handleTtsReady(ok, message) }
                    }

                    override fun onTtsAllDone() {
                        audioExecutor.execute { handleTtsAllDone() }
                    }

                    override fun onTtsError(message: String) {
                        audioExecutor.execute { handleTtsError(message) }
                    }

                    override fun onTtsPlaybackChanged(playing: Boolean) {
                        audioExecutor.execute {
                            if (!serviceActive) return@execute
                            ttsPlaying = playing
                            if (!playing) bargeGate.reset()
                        }
                    }

                    override fun onTtsUtteranceStarted(index: Int) {
                        audioExecutor.execute {
                            if (serviceActive) ttsCurrentIndex = index
                        }
                    }
                }
                synth.setRate(settings.ttsRate)
                synth.initialize(settings.ttsRate)
            }
            val capture = AudioCapture()
            capture.start()
            audioCapture = capture
            fullDuplexActive = settings.fullDuplexEnabled && capture.aecEnabled
            running = true
            startAudioReader(capture)
            updateState {
                it.copy(
                    phase = VoicePhase.IDLE,
                    partialTranscript = "",
                    isFollowUp = false,
                    notice = null,
                    error = null,
                    asrModelReady = asrEngine != null,
                    hasProfile = settings.effectiveProfile(null) != null,
                    aecAvailable = capture.aecEnabled,
                    fullDuplexActive = fullDuplexActive,
                )
            }
            mediaCheckCounter = 0
            refreshOtherAudioPlaying()
            settingsJob?.cancel()
            settingsJob = appScope.launch {
                settingsRepository.settings.collect { s ->
                    audioExecutor.execute { if (serviceActive) applySettings(s) }
                }
            }
            loadAsrAsync(force = false)
        } catch (e: Exception) {
            setFatalError("语音引擎启动失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun stopInternal() {
        serviceActive = false
        running = false
        audioReadRunning = false
        cancelTimer()
        settingsJob?.cancel()
        settingsJob = null
        llmTurnGen++
        chatJob?.cancel()
        chatJob = null
        invalidateAsrJob()
        invalidateWakeVerify()
        runCatching { audioCapture?.stop() }
        val reader = audioReader
        if (reader != null && reader !== Thread.currentThread()) {
            runCatching { reader.join(400) }
        }
        audioReader = null
        runCatching { audioCapture?.release() }
        audioCapture = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        runCatching { wakeEngine?.close() }
        wakeEngine = null
        runCatching { vad?.close() }
        vad = null
        runCatching { bargeVad?.close() }
        bargeVad = null
        runCatching { asrEngine?.close() }
        asrEngine = null
        asrLoading = false
        asrNeedsReload = false
        runCatching { audioFocus?.abandon() }
        audioFocus = null
        restoreCommunicationMode()
        runCatching { toneGenerator?.release() }
        toneGenerator = null
        loadedWakeSignature = null
        loadedWakeWord = null
        sessionConversationId = null
        resetTurnState()
        hadSpeech = false
        utteranceMs = 0
        silenceMs = 0
        followUpListening = false
        anySpeechEnqueued = false
        endAfterSpeech = false
        promptOnly = false
        chunker.reset()
        val fallbackWord = cachedSettings?.activeWakeWord()?.text ?: DEFAULT_WAKE_WORD.text
        val timeout = cachedSettings?.followUpTimeoutSec ?: 10
        val hasProfile = cachedSettings?.effectiveProfile(null) != null
        updateState {
            VoiceUiState(
                phase = VoicePhase.OFF,
                serviceRunning = false,
                wakeWord = fallbackWord,
                followUpTimeoutSec = timeout,
                hasProfile = hasProfile,
            )
        }
    }

    private fun setFatalError(message: String) {
        running = false
        audioReadRunning = false
        cancelTimer()
        settingsJob?.cancel()
        settingsJob = null
        llmTurnGen++
        chatJob?.cancel()
        chatJob = null
        invalidateAsrJob()
        invalidateWakeVerify()
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        runCatching { wakeEngine?.close() }
        wakeEngine = null
        runCatching { vad?.close() }
        vad = null
        runCatching { bargeVad?.close() }
        bargeVad = null
        runCatching { asrEngine?.close() }
        asrEngine = null
        asrLoading = false
        runCatching { audioFocus?.abandon() }
        audioFocus = null
        runCatching { audioCapture?.release() }
        audioCapture = null
        restoreCommunicationMode()
        runCatching { toneGenerator?.release() }
        toneGenerator = null
        loadedWakeSignature = null
        sessionConversationId = null
        promptOnly = false
        endAfterSpeech = false
        resetTurnState()
        updateState {
            it.copy(
                phase = VoicePhase.ERROR,
                error = message,
                notice = null,
                partialTranscript = "",
                isFollowUp = false,
                userEmotion = UserEmotion.NEUTRAL,
                speechStyle = SpeechStyle.WARM,
                fullDuplexActive = false,
            )
        }
    }

    /** 结束/清理一轮对话相关的全双工、聆听、TTS 续播与情绪状态。 */
    private fun resetTurnState() {
        bargeGate.reset()
        runCatching { bargeVad?.reset() }
        ttsPlaying = false
        ttsTextWindow = ""
        bargeEchoWindow = ""
        utteranceFromBargeIn = false
        currentEmotion = EmotionDetection()
        lastSpeechStyle = SpeechStyle.WARM
        wakeReplyInProgress = false
        postSpeechAction = null
        speechBufferStarted = false
        listenPreRoll.clear()
        wakePreRoll.clear()
        resetRecognizingState()
        energySpeechFrames = 0
        timeoutExtensions = 0
        turnSentences.clear()
        ttsCurrentIndex = 0
        clearInterruptedSpeech()
    }

    private fun resetRecognizingState() {
        recognizingSnapshot = FloatArray(0)
        recExtraFrames.clear()
        recSpeechFrames = 0
    }

    private fun clearInterruptedSpeech() {
        bargeInterruptedSentences = null
        bargeInterruptedEndAfter = false
        bargeInterruptedPostAction = null
        bargeInterruptedPromptOnly = false
        bargeInterruptedWakeReply = false
        bargeInterruptedNotice = null
        bargeInterruptedFromSpeak = false
    }

    private fun invalidateAsrJob() {
        asrGeneration++
        asrJob?.cancel()
        asrJob = null
    }

    private fun invalidateWakeVerify() {
        wakeVerifyGen++
        wakeVerifyJob?.cancel()
        wakeVerifyJob = null
        wakeVerifyInProgress = false
        wakeVerifyFrames = ArrayList()
    }

    private fun resetBargeState() {
        bargeGate.reset()
        runCatching { bargeVad?.reset() }
        ttsPlaying = false
    }

    private fun enterCommunicationMode() {
        val am = audioManager ?: context.getSystemService(AudioManager::class.java)?.also { audioManager = it } ?: return
        if (savedAudioMode == null) savedAudioMode = am.mode
        runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
        // 通话模式默认把声音路由到听筒；显式切换到扬声器，既保证外放播报也让 AEC 参考外放回声
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val speaker = am.availableCommunicationDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
                if (speaker != null) am.setCommunicationDevice(speaker)
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            }
        }
    }

    private fun restoreCommunicationMode() {
        val am = audioManager ?: return
        val prev = savedAudioMode ?: return
        savedAudioMode = null
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
        }
        runCatching { am.mode = prev }
    }

    private fun applySettings(s: AppSettings) {
        cachedSettings = s
        if (s.ttsRate != lastTtsRate) {
            lastTtsRate = s.ttsRate
            tts?.setRate(s.ttsRate)
        }
        val hasProfile = s.effectiveProfile(null) != null
        val word = s.activeWakeWord()
        val sig = signature(word)
        if (running && wakeEngine != null && sig != loadedWakeSignature) {
            val loaded = reloadWakeWord(word)
            if (loaded != null) {
                updateState { it.copy(wakeWord = loaded.text) }
            }
        } else if (sig == loadedWakeSignature && _uiState.value.wakeWord != word.text) {
            updateState { it.copy(wakeWord = word.text) }
        }
        val desiredDuplex = s.fullDuplexEnabled && audioCapture?.aecEnabled == true
        if (desiredDuplex != fullDuplexActive) {
            fullDuplexActive = desiredDuplex
            if (!desiredDuplex) {
                runCatching { bargeVad?.reset() }
                bargeGate.reset()
            }
        }
        updateState {
            it.copy(
                followUpTimeoutSec = s.followUpTimeoutSec,
                hasProfile = hasProfile,
                aecAvailable = audioCapture?.aecEnabled,
                fullDuplexActive = fullDuplexActive,
            )
        }
    }

    private fun resolveKeyword(word: WakeWord): Pair<WakeWord, String>? {
        val direct = parser.tokensFor(word.text, word.pinyin)
        if (direct is TokenResult.Ok) return word to direct.keywordLine
        val fallback = parser.tokensFor(DEFAULT_WAKE_WORD.text, DEFAULT_WAKE_WORD.pinyin)
        if (fallback is TokenResult.Ok) return DEFAULT_WAKE_WORD to fallback.keywordLine
        return null
    }

    private fun reloadWakeWord(word: WakeWord): WakeWord? {
        val resolved = resolveKeyword(word) ?: return null
        return try {
            val file = modelManager.writeKeywordsFile(resolved.second)
            wakeEngine?.reload(file, WakeMediaPolicy.tuningFor(wakeTuningMedia))
            wakeKeywordLine = resolved.second
            loadedWakeSignature = signature(resolved.first)
            loadedWakeWord = resolved.first
            wakePreRoll.clear()
            invalidateWakeVerify()
            resolved.first
        } catch (_: Exception) {
            null
        }
    }

    // ---------- 其他音频播放检测 / 媒体下唤醒确认 ----------

    /** IDLE 时刷新「其他音频是否在播放」并按需切换 KWS 灵敏度（媒体播放时更灵敏 + ASR 确认）。 */
    private fun refreshOtherAudioPlaying() {
        val musicActive = runCatching { audioManager?.isMusicActive == true }.getOrDefault(false)
        otherAudioPlaying = musicActive
        val idle = _uiState.value.phase == VoicePhase.IDLE
        if (!idle) return
        if (musicActive == wakeTuningMedia) return
        wakeTuningMedia = musicActive
        wakePreRoll.clear()
        invalidateWakeVerify()
        val engine = wakeEngine
        if (engine != null && wakeKeywordLine.isNotEmpty()) {
            runCatching {
                engine.reload(
                    modelManager.writeKeywordsFile(wakeKeywordLine),
                    WakeMediaPolicy.tuningFor(wakeTuningMedia),
                )
            }
            dbg("wakeTuning media=$wakeTuningMedia")
        }
    }

    private fun handleIdleFrame(frame: FloatArray) {
        mediaCheckCounter++
        if (mediaCheckCounter >= 32) {
            mediaCheckCounter = 0
            refreshOtherAudioPlaying()
        }
        if (wakeVerifyInProgress) {
            // 唤醒确认期间继续缓存音频，确认成功后与预卷一起回填（不丢失确认延迟期间的提问开头）
            if (wakeVerifyFrames.size < WakeMediaPolicy.CONFIRM_MAX_FRAMES) wakeVerifyFrames.add(frame)
            return
        }
        val keyword = try {
            wakeEngine?.accept(frame)
        } catch (_: Exception) {
            null
        }
        val now = System.currentTimeMillis()
        if (!keyword.isNullOrEmpty() && now >= wakeRejectCooldownUntil) {
            // 连同唤醒词尾音/紧随其后的提问开头一起回填，避免 KWS 解码延迟导致首字丢失
            val snapshotFrames = ArrayList<FloatArray>(wakePreRoll.size + 1).apply {
                addAll(wakePreRoll)
                add(frame)
            }
            wakePreRoll.clear()
            if (otherAudioPlaying && wakeTuningMedia) {
                startWakeVerification(snapshotFrames)
            } else {
                onWakeDetected(snapshotFrames)
            }
            return
        }
        wakePreRoll.addLast(frame)
        while (wakePreRoll.size > WAKE_PRE_ROLL_FRAMES) wakePreRoll.removeFirst()
    }

    /** 媒体播放时 KWS 命中后用离线模型确认候选音频确实包含唤醒词，避免音乐歌词误唤醒。 */
    private fun startWakeVerification(initialFrames: List<FloatArray>) {
        val engine = asrEngine
        if (engine == null) {
            onWakeDetected(initialFrames)
            return
        }
        val wakeWord = loadedWakeWord?.text ?: cachedSettings?.activeWakeWord()?.text ?: DEFAULT_WAKE_WORD.text
        val gen = ++wakeVerifyGen
        wakeVerifyJob?.cancel()
        wakeVerifyInProgress = true
        wakeVerifyFrames = ArrayList(initialFrames)
        dbg("wakeVerify start frames=${initialFrames.size}")
        wakeVerifyJob = appScope.launch(Dispatchers.Default) {
            val audio = flattenFrames(initialFrames)
            val text = try {
                engine.decodeSamples(audio)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ""
            }
            audioExecutor.execute {
                if (!serviceActive || gen != wakeVerifyGen) return@execute
                wakeVerifyInProgress = false
                wakeVerifyJob = null
                val confirmed = WakeMediaPolicy.matchesWakeWord(text, wakeWord)
                dbg("wakeVerify len=${text.length} confirmed=$confirmed")
                if (confirmed) {
                    val frames = ArrayList(wakeVerifyFrames)
                    wakeVerifyFrames = ArrayList()
                    onWakeDetected(frames)
                } else {
                    wakeVerifyFrames = ArrayList()
                    wakePreRoll.clear()
                    wakeRejectCooldownUntil = System.currentTimeMillis() + WakeMediaPolicy.REJECT_COOLDOWN_MS
                    runCatching { wakeEngine?.reset() }
                }
            }
        }
    }

    private fun flattenFrames(frames: List<FloatArray>): FloatArray {
        var total = 0
        for (f in frames) total += f.size
        val out = FloatArray(total)
        var offset = 0
        for (f in frames) {
            System.arraycopy(f, 0, out, offset, f.size)
            offset += f.size
        }
        return out
    }

    private fun signature(word: WakeWord): String = "${word.text}|${word.pinyin.joinToString(" ")}"

    // ---------- ASR 模型加载 ----------

    private fun loadAsrAsync(force: Boolean) {
        if (!serviceActive) return
        if (asrLoading) {
            asrNeedsReload = true
            return
        }
        val paths = modelManager.asrPaths()
        if (paths == null) {
            if (asrEngine != null) {
                runCatching { asrEngine?.close() }
                asrEngine = null
            }
            asrNeedsReload = false
            asrLoadError = null
            updateState { it.copy(asrModelReady = false) }
            return
        }
        if (asrEngine != null && !force) return
        asrLoading = true
        asrLoadError = null
        asrNeedsReload = false
        appScope.launch(Dispatchers.Default) {
            val result = runCatching { SherpaAsrEngine(paths) }
            audioExecutor.execute {
                asrLoading = false
                if (!serviceActive) {
                    result.getOrNull()?.let { runCatching { it.close() } }
                    return@execute
                }
                result.onSuccess { engine ->
                    if (asrEngine != null && !force) {
                        runCatching { engine.close() }
                    } else {
                        runCatching { asrEngine?.close() }
                        asrEngine = engine
                        asrLoadError = null
                        updateState { it.copy(asrModelReady = true) }
                    }
                    if (asrNeedsReload) {
                        asrNeedsReload = false
                        loadAsrAsync(force = true)
                    }
                }.onFailure { e ->
                    asrLoadError = e.message ?: e.javaClass.simpleName
                    updateState { it.copy(asrModelReady = asrEngine != null) }
                    if (asrNeedsReload) {
                        asrNeedsReload = false
                        loadAsrAsync(force = true)
                    }
                }
            }
        }
    }

    private fun applyAsrReload() {
        asrNeedsReload = false
        if (!modelManager.hasAsrModel()) {
            runCatching { asrEngine?.close() }
            asrEngine = null
            asrLoading = false
            updateState { it.copy(asrModelReady = false) }
            return
        }
        loadAsrAsync(force = true)
    }

    // ---------- 音频采集 ----------

    private fun startAudioReader(capture: AudioCapture) {
        audioReadRunning = true
        val frameSamples = capture.frameSamples
        val reader = Thread({
            val shorts = ShortArray(frameSamples)
            val pending = FloatArray(frameSamples)
            var pendingCount = 0
            while (audioReadRunning) {
                val n = try {
                    capture.read(shorts)
                } catch (e: Exception) {
                    audioExecutor.execute { if (audioReadRunning) handleAudioReadError(e) }
                    break
                }
                if (n <= 0) continue
                var i = 0
                while (i < n) {
                    val take = minOf(n - i, frameSamples - pendingCount)
                    for (j in 0 until take) {
                        pending[pendingCount + j] = shorts[i + j] / 32768f
                    }
                    pendingCount += take
                    i += take
                    if (pendingCount == frameSamples) {
                        val frame = pending.copyOf()
                        pendingCount = 0
                        audioExecutor.execute { if (audioReadRunning) handleFrame(frame) }
                    }
                }
            }
        }, "voice-audio-reader")
        reader.isDaemon = true
        audioReader = reader
        reader.start()
    }

    private fun handleFrame(frame: FloatArray) {
        if (!serviceActive || !running) return
        val phase = _uiState.value.phase
        when (phase) {
            VoicePhase.IDLE -> handleIdleFrame(frame)
            VoicePhase.LISTENING -> processListeningFrame(frame)
            VoicePhase.RECOGNIZING -> processRecognizingFrame(frame)
            VoicePhase.THINKING, VoicePhase.SPEAKING -> {
                // 全双工打断只在活跃会话内生效；提示语（promptOnly）和无会话时不监测
                if (fullDuplexActive && !promptOnly && sessionConversationId != null) {
                    handleBargeInFrame(frame, thinking = phase == VoicePhase.THINKING)
                }
            }
            else -> Unit
        }
    }

    private fun handleBargeInFrame(frame: FloatArray, thinking: Boolean) {
        val peak = VoiceSessionRules.framePeak(frame)
        val vadSpeech = try {
            bargeVad?.isSpeech(frame) ?: false
        } catch (_: Exception) {
            false
        }
        val speaking = _uiState.value.phase == VoicePhase.SPEAKING
        // 播报时要求 VAD 人声且峰值高于最低能量门限（过滤 AEC 残余/近零帧导致的误打断）
        val speech = if (speaking) vadSpeech && peak >= BARGE_MIN_PEAK else vadSpeech
        val result = bargeGate.onFrame(frame, speech, thinking, ttsPlaying)
        if (result.triggered) {
            triggerBargeIn(result.frames, wasSpeaking = !thinking || ttsPlaying)
        }
    }

    /** 用户在 AI 思考/播报时开口打断：取消本轮生成与播报，把候选音频写入离线 ASR 缓冲并进入聆听。 */
    private fun triggerBargeIn(frames: List<FloatArray>, wasSpeaking: Boolean) {
        if (!fullDuplexActive || promptOnly || sessionConversationId == null) {
            bargeGate.reset()
            return
        }
        dbg("bargeIn frames=${frames.size} phase=${_uiState.value.phase}")
        // 保存播报现场：若后续发现是误打断（回声/空文本），从当前句开始续播剩余内容
        val wasSpeakingPhase = _uiState.value.phase == VoicePhase.SPEAKING
        if (wasSpeakingPhase && turnSentences.isNotEmpty()) {
            val startIdx = ttsCurrentIndex.coerceIn(0, turnSentences.size - 1)
            bargeInterruptedSentences = turnSentences.drop(startIdx)
            bargeInterruptedEndAfter = endAfterSpeech
            bargeInterruptedPostAction = postSpeechAction
            bargeInterruptedPromptOnly = promptOnly
            bargeInterruptedWakeReply = wakeReplyInProgress
            bargeInterruptedNotice = _uiState.value.notice
            bargeInterruptedFromSpeak = true
        } else {
            clearInterruptedSpeech()
        }
        llmTurnGen++
        chatJob?.cancel()
        chatJob = null
        tts?.stop()
        chunker.reset()
        promptOnly = false
        wakeReplyInProgress = false
        endAfterSpeech = false
        postSpeechAction = null
        anySpeechEnqueued = false
        // 最近送入 TTS 的文本留作本轮回声校验窗口（转写结果与它高度重合时判为残余回声）
        bargeEchoWindow = ttsTextWindow
        ttsTextWindow = ""
        ttsPlaying = false
        bargeGate.reset()
        startListeningInternal(
            followUp = false,
            timeoutMs = VoiceSessionRules.NO_SPEECH_TIMEOUT_MS,
            notice = if (wasSpeaking) "已打断，请继续说" else "请继续说",
            fromBargeIn = true,
        )
        cancelTimer()
        val engine = asrEngine
        if (engine == null) {
            endSessionToIdle(notice = "语音识别引擎不可用", keepNotice = true)
            return
        }
        var accepted = 0
        for (f in frames) {
            runCatching { engine.accept(f) }
            accepted++
        }
        val frameMs = (frames.firstOrNull()?.size ?: 512) * 1000 / 16000
        hadSpeech = true
        utteranceMs = accepted * frameMs
        silenceMs = 0
        runCatching { vad?.reset() }
        updateState { it.copy(isFollowUp = false, notice = if (wasSpeaking) "已打断，请继续说" else null) }
    }

    private fun handleAudioReadError(e: Exception) {
        if (!serviceActive || !running) return
        setFatalError("读取麦克风失败：${e.message ?: "设备可能被其他应用占用"}")
    }

    private fun playEarcon() {
        runCatching { toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP2, 120) }
    }

    // ---------- 唤醒与聆听 ----------

    private fun onWakeDetected(wakePreRollFrames: List<FloatArray> = emptyList()) {
        dbg("wakeDetected")
        invalidateWakeVerify()
        wakeRejectCooldownUntil = 0L
        wakePreRoll.clear()
        val settings = cachedSettings ?: return
        if (settings.effectiveProfile(null) == null) {
            speakPromptAndReturnToIdle("还没有配置 AI 模型，请先打开应用完成设置", "请先在设置中配置 AI 模型")
            return
        }
        if (asrEngine == null) {
            val msg = when {
                asrLoading -> "语音识别引擎正在加载，请稍候再试"
                asrLoadError != null -> "语音识别模型加载失败，请打开应用查看"
                else -> "还没有下载语音识别模型，请打开应用下载或导入"
            }
            speakPromptAndReturnToIdle(msg, msg)
            return
        }
        val focus = audioFocus
        if (focus == null || !focus.request()) {
            updateState { it.copy(notice = "音频被其他应用占用，暂时无法开始语音对话") }
            return
        }
        val conversationId = UUID.randomUUID().toString()
        // 每次唤醒都是全新会话：清空旧消息/附件/天气上下文并取消旧生成任务
        val voicePrompt = VoiceSessionRules.buildVoiceSystemPrompt(settings)
        chatRepository.startNewSession(
            id = conversationId,
            source = ConversationSource.VOICE,
            systemPrompt = voicePrompt,
            profileId = null,
        )
        sessionConversationId = conversationId
        llmTurnGen++
        chunker.reset()
        promptOnly = false
        endAfterSpeech = false
        anySpeechEnqueued = false
        invalidateAsrJob()
        resetTurnState()
        tts?.beginTurn()
        enterCommunicationMode()
        updateState {
            it.copy(
                conversationId = conversationId,
                lastUserText = null,
                assistantPartial = "",
                error = null,
                notice = null,
                partialTranscript = "",
                isFollowUp = false,
                userEmotion = UserEmotion.NEUTRAL,
                speechStyle = SpeechStyle.WARM,
            )
        }
        startListeningInternal(followUp = false, timeoutMs = VoiceSessionRules.NO_SPEECH_TIMEOUT_MS, notice = null)
        val engine = asrEngine
        if (engine != null) {
            for (f in wakePreRollFrames) runCatching { engine.accept(f) }
        }
        wakeStripPending = true
        if (settings.wakeReplyEnabled) {
            // 宽限窗口：用户紧接着说问题（一口气提问）则不播唤醒回应，直接进入识别
            scheduleTimeout(TimerKind.WAKE_GRACE, VoiceSessionRules.WAKE_GRACE_MS)
        }
        playEarcon()
    }

    private fun startListeningInternal(
        followUp: Boolean,
        timeoutMs: Long,
        notice: String?,
        fromBargeIn: Boolean = false,
    ) {
        dbg("startListening followUp=$followUp fromBarge=$fromBargeIn timeout=$timeoutMs")
        cancelTimer()
        invalidateAsrJob()
        wakeReplyInProgress = false
        wakeStripPending = false
        hadSpeech = false
        utteranceMs = 0
        silenceMs = 0
        listenIgnoreFrames = if (fromBargeIn) 0 else LISTEN_IGNORE_FRAMES
        followUpListening = followUp
        utteranceFromBargeIn = fromBargeIn
        if (!fromBargeIn) bargeEchoWindow = ""
        // 未检测到人声前只保留短预卷环，不把等待静音写入 ASR 缓冲；barge 场景候选音频已直接写入缓冲
        speechBufferStarted = fromBargeIn
        listenPreRoll.clear()
        energySpeechFrames = 0
        frameCounter = 0
        lastVoiceActivityFrame = -1L
        timeoutExtensions = 0
        resetRecognizingState()
        runCatching { asrEngine?.start() }
        runCatching { vad?.reset() }
        resetBargeState()
        updateState {
            it.copy(
                phase = VoicePhase.LISTENING,
                isFollowUp = followUp,
                partialTranscript = "",
                notice = notice,
            )
        }
        scheduleTimeout(if (followUp) TimerKind.FOLLOW_UP else TimerKind.NO_SPEECH, timeoutMs)
    }

    private fun processListeningFrame(frame: FloatArray) {
        val engine = asrEngine
        if (engine == null) {
            handleAsrError(IllegalStateException("语音识别引擎不可用"))
            return
        }
        frameCounter++
        val frameMs = (frame.size * 1000 / 16000).coerceAtLeast(1)
        val peak = VoiceSessionRules.framePeak(frame)
        val rms = VoiceSessionRules.frameRms(frame)
        val vadSpeech = try {
            vad?.isSpeech(frame) ?: false
        } catch (_: Exception) {
            false
        }
        val energetic = VoiceSessionRules.isEnergeticSpeech(peak, rms)
        energySpeechFrames = if (energetic) energySpeechFrames + 1 else 0
        val speech = vadSpeech || energySpeechFrames >= VoiceSessionRules.ENERGY_FALLBACK_FRAMES
        if (vadSpeech || energetic) lastVoiceActivityFrame = frameCounter

        if (listenIgnoreFrames > 0) {
            listenIgnoreFrames--
            if (!speechBufferStarted) {
                addListenPreRoll(frame)
            } else {
                try {
                    engine.accept(frame)
                } catch (e: Exception) {
                    handleAsrError(e)
                    return
                }
            }
            return
        }
        if (!hadSpeech) {
            if (!speech) {
                addListenPreRoll(frame)
                return
            }
            dbg("speechStart fromBarge=$utteranceFromBargeIn")
            hadSpeech = true
            cancelTimer()
            timeoutExtensions = 0
            if (!speechBufferStarted) {
                speechBufferStarted = true
                try {
                    for (f in listenPreRoll) engine.accept(f)
                    engine.accept(frame)
                } catch (e: Exception) {
                    handleAsrError(e)
                    return
                }
                listenPreRoll.clear()
            }
            updateState { it.copy(isFollowUp = false, notice = null) }
        } else {
            try {
                engine.accept(frame)
            } catch (e: Exception) {
                handleAsrError(e)
                return
            }
        }
        if (speech) {
            silenceMs = 0
        } else {
            silenceMs += frameMs
        }
        utteranceMs += frameMs
        if (VoiceSessionRules.shouldEndUtterance(hadSpeech, silenceMs, utteranceMs)) {
            dbg("endpoint utteranceMs=$utteranceMs silenceMs=$silenceMs")
            finalizeUtterance()
        }
    }

    private fun addListenPreRoll(frame: FloatArray) {
        listenPreRoll.addLast(frame)
        while (listenPreRoll.size > LISTEN_PRE_ROLL_FRAMES) listenPreRoll.removeFirst()
    }

    private fun finalizeUtterance() {
        val engine = asrEngine ?: return
        cancelTimer()
        invalidateAsrJob()
        runCatching { vad?.reset() }
        val audio = runCatching { engine.snapshot() }.getOrElse {
            handleAsrError(it)
            return
        }
        val wasFollowUp = followUpListening
        val fromBarge = utteranceFromBargeIn
        val spokenMs = utteranceMs
        followUpListening = false
        utteranceFromBargeIn = false
        hadSpeech = false
        utteranceMs = 0
        silenceMs = 0
        speechBufferStarted = false
        listenPreRoll.clear()
        recFollowUp = wasFollowUp
        recFromBarge = fromBarge
        recUtteranceMs = spokenMs
        recExtraFrames.clear()
        recSpeechFrames = 0
        recognizingSnapshot = audio
        if (audio.isEmpty()) {
            onRecognized("", wasFollowUp, fromBarge)
            return
        }
        val gen = asrGeneration
        updateState {
            it.copy(
                phase = VoicePhase.RECOGNIZING,
                isFollowUp = wasFollowUp,
                partialTranscript = "",
                notice = null,
            )
        }
        asrJob = appScope.launch(Dispatchers.Default) {
            val text = try {
                engine.decodeSamples(audio).trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                audioExecutor.execute {
                    if (serviceActive && gen == asrGeneration) handleAsrError(e)
                }
                return@launch
            }
            audioExecutor.execute {
                if (!serviceActive || gen != asrGeneration) return@execute
                onRecognized(text, wasFollowUp, fromBarge)
            }
        }
    }

    /** RECOGNIZING 解码期间持续监听：若停顿后用户又继续说话，取消本次识别并把音频并入同一句继续聆听。 */
    private fun processRecognizingFrame(frame: FloatArray) {
        if (recExtraFrames.size >= REC_EXTRA_MAX_FRAMES) return
        recExtraFrames.add(frame)
        val peak = VoiceSessionRules.framePeak(frame)
        val rms = VoiceSessionRules.frameRms(frame)
        val vadSpeech = try {
            vad?.isSpeech(frame) ?: false
        } catch (_: Exception) {
            false
        }
        val speech = vadSpeech || VoiceSessionRules.isEnergeticSpeech(peak, rms)
        if (speech) recSpeechFrames++ else recSpeechFrames = 0
        if (VoiceSessionRules.shouldResumeDuringRecognizing(recSpeechFrames)) {
            resumeListeningFromRecognizing()
        }
    }

    private fun resumeListeningFromRecognizing() {
        val engine = asrEngine ?: return
        if (sessionConversationId == null) return
        val snapshot = recognizingSnapshot
        if (snapshot.isEmpty() && recExtraFrames.isEmpty()) return
        val wasFollowUp = recFollowUp
        val fromBarge = recFromBarge
        val extraMs = recExtraFrames.size * VoiceSessionRules.FRAME_MS
        val stripPending = wakeStripPending
        val extra = ArrayList(recExtraFrames)
        dbg("resumeListening extraFrames=${extra.size}")
        invalidateAsrJob()
        runCatching { vad?.reset() }
        startListeningInternal(
            followUp = wasFollowUp,
            timeoutMs = VoiceSessionRules.NO_SPEECH_TIMEOUT_MS,
            notice = null,
            fromBargeIn = fromBarge,
        )
        wakeStripPending = stripPending
        cancelTimer()
        runCatching {
            engine.start()
            if (snapshot.isNotEmpty()) engine.accept(snapshot)
            for (f in extra) engine.accept(f)
        }
        speechBufferStarted = true
        hadSpeech = true
        silenceMs = 0
        utteranceMs = (recUtteranceMs + extraMs).coerceAtMost(VoiceSessionRules.MAX_UTTERANCE_MS)
        listenIgnoreFrames = 0
        recExtraFrames.clear()
        recSpeechFrames = 0
        updateState { it.copy(isFollowUp = false, notice = null) }
    }

    private fun onRecognized(rawText: String, wasFollowUp: Boolean, fromBarge: Boolean) {
        asrJob = null
        recognizingSnapshot = FloatArray(0)
        val text = if (wakeStripPending && !fromBarge && !wasFollowUp) {
            wakeStripPending = false
            stripWakePrefix(rawText)
        } else {
            rawText
        }
        dbg("recognized len=${text.length} rawLen=${rawText.length} fromBarge=$fromBarge wasFollowUp=$wasFollowUp")
        if (text.isEmpty()) {
            if (fromBarge && tryResumeInterruptedSpeech()) return
            startListeningInternal(
                followUp = wasFollowUp || fromBarge,
                timeoutMs = VoiceSessionRules.EMPTY_RETRY_TIMEOUT_MS,
                notice = "没听清，请再说一遍",
            )
            return
        }
        if (fromBarge && EchoTextGuard.isLikelyEcho(text, bargeEchoWindow)) {
            // AEC 残余回声/误触发：若是误打断则续播剩余回答；否则回到重听，保持会话不中断
            if (tryResumeInterruptedSpeech()) return
            startListeningInternal(
                followUp = true,
                timeoutMs = VoiceSessionRules.EMPTY_RETRY_TIMEOUT_MS,
                notice = "没听清，请再说一遍",
            )
            return
        }
        if (!fromBarge) clearInterruptedSpeech()
        if (VoiceSessionRules.isExitCommand(text)) {
            updateState { it.copy(partialTranscript = "") }
            playEarcon()
            endSessionToIdle()
            return
        }
        updateState { it.copy(partialTranscript = "") }
        val simpleControl = deviceCommandParser.parseSimpleControl(text)
        when {
            simpleControl != null -> startDeviceCommand(text, simpleControl)
            deviceCommandParser.looksLikeCandidate(text) -> beginDeviceCommandCheck(text)
            else -> beginThinking(text)
        }
    }

    /** 误打断（回声/空文本）后的续播：从被打断的当前句开始重新播报剩余句子，并恢复原有收尾动作。 */
    private fun tryResumeInterruptedSpeech(): Boolean {
        if (!bargeInterruptedFromSpeak) return false
        val remaining = bargeInterruptedSentences
        val hadPost = bargeInterruptedPostAction != null
        if (remaining.isNullOrEmpty() && !hadPost && !bargeInterruptedEndAfter && !bargeInterruptedWakeReply && !bargeInterruptedPromptOnly) {
            clearInterruptedSpeech()
            return false
        }
        val endAfter = bargeInterruptedEndAfter
        val post = bargeInterruptedPostAction
        val prompt = bargeInterruptedPromptOnly
        val wake = bargeInterruptedWakeReply
        val notice = bargeInterruptedNotice
        dbg("resumeSpeech sentences=${remaining?.size ?: 0} wake=$wake prompt=$prompt endAfter=$endAfter")
        clearInterruptedSpeech()
        val list = remaining.orEmpty()
        turnSentences.clear()
        turnSentences.addAll(list)
        ttsCurrentIndex = 0
        endAfterSpeech = endAfter
        postSpeechAction = post
        promptOnly = prompt
        wakeReplyInProgress = wake
        chunker.reset()
        anySpeechEnqueued = list.isNotEmpty()
        resetBargeState()
        ttsTextWindow = ""
        tts?.beginTurn()
        updateState {
            it.copy(
                phase = VoicePhase.SPEAKING,
                isFollowUp = false,
                partialTranscript = "",
                notice = notice,
                error = null,
            )
        }
        for (s in list) {
            tts?.speak(s, lastSpeechStyle)
            appendTtsWindow(s)
        }
        tts?.streamFinished()
        scheduleTimeout(TimerKind.PROMPT, VoiceSessionRules.PROMPT_FALLBACK_MS)
        return true
    }

    private fun handleAsrError(e: Throwable) {
        runCatching { asrEngine?.close() }
        asrEngine = null
        asrLoading = false
        endSessionToIdle(notice = "语音识别异常，正在重新加载", keepNotice = true)
        updateState { it.copy(asrModelReady = false) }
        loadAsrAsync(force = true)
    }

    // ---------- 设备指令（语音音乐/高德导航） ----------

    /** 统一准备新一轮思考/播报的状态（清理上一轮打断/回声/情绪/待执行动作）。 */
    private fun prepareTurn(text: String, detection: EmotionDetection) {
        chunker.reset()
        anySpeechEnqueued = false
        endAfterSpeech = false
        promptOnly = false
        wakeReplyInProgress = false
        postSpeechAction = null
        turnSentences.clear()
        ttsCurrentIndex = 0
        clearInterruptedSpeech()
        resetBargeState()
        bargeEchoWindow = ""
        utteranceFromBargeIn = false
        ttsTextWindow = ""
        currentEmotion = detection
        lastSpeechStyle = SpeechStylePolicy.styleFor(detection, "")
        tts?.beginTurn()
        updateState {
            it.copy(
                phase = VoicePhase.THINKING,
                isFollowUp = false,
                lastUserText = text,
                partialTranscript = "",
                assistantPartial = "",
                notice = null,
                error = null,
                userEmotion = detection.emotion,
                speechStyle = lastSpeechStyle,
            )
        }
    }

    /** 疑似设备指令：先让大模型抽取结构化指令；模型不可用/无效时回退本地规则；都不是则走普通聊天。 */
    private fun beginDeviceCommandCheck(text: String) {
        dbg("deviceCheck start")
        val gen = ++llmTurnGen
        prepareTurn(text, EmotionDetection())
        chatJob?.cancel()
        chatJob = appScope.launch(Dispatchers.IO) {
            val command: DeviceCommand? = try {
                when (val extraction = chatRepository.extractDeviceCommand(text)) {
                    is DeviceCommandExtraction.Command -> extraction.command
                    DeviceCommandExtraction.NotACommand -> null
                    DeviceCommandExtraction.Unavailable -> deviceCommandParser.parseLocal(text)
                }
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Exception) {
                deviceCommandParser.parseLocal(text)
            }
            dbg("deviceCheck result=${command?.let { it::class.simpleName } ?: "none"}")
            audioExecutor.execute {
                if (!serviceActive || gen != llmTurnGen) return@execute
                if (command != null) startDeviceCommand(text, command) else beginThinking(text)
            }
        }
    }

    /** 执行设备指令并在本地记录一轮对话，最后播报确认语（播完再调起外部 App）。 */
    private fun startDeviceCommand(text: String, command: DeviceCommand) {
        val conversationId = sessionConversationId ?: return
        dbg("startDeviceCommand ${command::class.simpleName}")
        val gen = ++llmTurnGen
        prepareTurn(text, EmotionDetection())
        chatJob?.cancel()
        chatJob = appScope.launch(Dispatchers.IO) {
            dbg("deviceExec launch")
            val settings = cachedSettings ?: runCatching { settingsRepository.settings.first() }.getOrNull()
            dbg("deviceExec settings=${settings != null} keyBlank=${settings?.amapWebKey?.isBlank()} music=${settings?.musicAppId}")
            if (settings == null) {
                audioExecutor.execute {
                    if (serviceActive && gen == llmTurnGen) {
                        speakDeviceResult("读取设置失败，请稍后重试。", null)
                    }
                }
                return@launch
            }
            val result = try {
                deviceActionService.execute(command, settings).also {
                    dbg("deviceExec done len=${it.speechText.length} hasAction=${it.postSpeechAction != null}")
                }
            } catch (e: CancellationException) {
                dbg("deviceExec cancelled")
                return@launch
            } catch (e: Exception) {
                dbg("deviceExec error ${e.javaClass.simpleName}: ${e.message}")
                DeviceActionService.DeviceActionResult("执行指令失败：${e.message ?: "请稍后重试"}")
            }
            try {
                ensureActive()
            } catch (e: CancellationException) {
                dbg("deviceExec inactive")
                return@launch
            }
            val recorded = runCatching {
                chatRepository.recordLocalExchange(
                    conversationId = conversationId,
                    userText = text,
                    assistantText = result.speechText,
                    source = MessageSource.VOICE,
                )
            }
            dbg("deviceExec recorded=$recorded")
            audioExecutor.execute {
                if (!serviceActive || gen != llmTurnGen) return@execute
                speakDeviceResult(result.speechText, result.postSpeechAction)
            }
        }
    }

    /** 播报设备指令的确认/引导语；TTS 播完后执行 postAction 并结束本次语音会话（释放音频焦点给音乐/高德）。 */
    private fun speakDeviceResult(speech: String, postAction: (() -> Unit)?) {
        if (!serviceActive) return
        dbg("speakDeviceResult len=${speech.length} hasAction=${postAction != null}")
        postSpeechAction = postAction
        endAfterSpeech = true
        promptOnly = false
        wakeReplyInProgress = false
        turnSentences.clear()
        turnSentences.add(speech)
        ttsCurrentIndex = 0
        clearInterruptedSpeech()
        chunker.reset()
        anySpeechEnqueued = true
        resetBargeState()
        ttsTextWindow = ""
        lastSpeechStyle = SpeechStyle.WARM
        tts?.beginTurn()
        updateState {
            it.copy(
                phase = VoicePhase.SPEAKING,
                isFollowUp = false,
                partialTranscript = "",
                assistantPartial = speech,
                notice = null,
                error = null,
                speechStyle = SpeechStyle.WARM,
            )
        }
        tts?.speak(speech, SpeechStyle.WARM)
        appendTtsWindow(speech)
        tts?.streamFinished()
    }

    // ---------- LLM + TTS ----------

    private fun beginThinking(text: String) {
        val conversationId = sessionConversationId ?: return
        dbg("beginThinking")
        val gen = ++llmTurnGen
        val settings = cachedSettings
        val detection = if (settings?.emotionEnabled != false) emotionDetector.detect(text) else EmotionDetection()
        prepareTurn(text, detection)
        chatJob?.cancel()
        chatJob = appScope.launch(Dispatchers.IO) {
            val result: SendResult = try {
                chatRepository.sendUserMessage(
                    conversationId = conversationId,
                    text = text,
                    source = MessageSource.VOICE,
                    onDelta = { contentDelta, _ ->
                        if (contentDelta.isNotEmpty()) {
                            audioExecutor.execute {
                                if (serviceActive && gen == llmTurnGen) onLlmDelta(gen, contentDelta)
                            }
                        }
                    },
                )
            } catch (e: CancellationException) {
                return@launch
            } catch (e: Exception) {
                SendResult.Failed(null, e.message ?: "生成失败")
            }
            audioExecutor.execute {
                if (serviceActive && gen == llmTurnGen) onLlmFinished(gen, result)
            }
        }
    }

    private fun onLlmDelta(gen: Int, delta: String) {
        if (!serviceActive || gen != llmTurnGen) return
        updateState { it.copy(assistantPartial = it.assistantPartial + delta) }
        val sentences = chunker.feed(delta)
        enqueueSentences(sentences)
    }

    private fun enqueueSentences(sentences: List<String>) {
        if (sentences.isEmpty() || !serviceActive) return
        val emotionOn = cachedSettings?.emotionEnabled != false
        for (s in sentences) {
            val style = if (emotionOn) {
                SpeechStylePolicy.styleFor(currentEmotion, _uiState.value.assistantPartial)
            } else {
                SpeechStyle.WARM
            }
            lastSpeechStyle = style
            turnSentences.add(s)
            tts?.speak(s, style)
            appendTtsWindow(s)
        }
        anySpeechEnqueued = true
        if (_uiState.value.phase == VoicePhase.THINKING) {
            dbg("speakStart")
            updateState { it.copy(phase = VoicePhase.SPEAKING, speechStyle = lastSpeechStyle) }
        } else if (_uiState.value.speechStyle != lastSpeechStyle) {
            updateState { it.copy(speechStyle = lastSpeechStyle) }
        }
    }

    private fun appendTtsWindow(text: String) {
        ttsTextWindow += text
        if (ttsTextWindow.length > TTS_TEXT_WINDOW_MAX) {
            ttsTextWindow = ttsTextWindow.takeLast(TTS_TEXT_WINDOW_MAX)
        }
    }

    private fun onLlmFinished(gen: Int, result: SendResult) {
        if (!serviceActive || gen != llmTurnGen) return
        val tail = chunker.flush()
        enqueueSentences(tail)
        if (result is SendResult.Failed) {
            val message = result.message
            updateState { it.copy(error = message, notice = "上次请求失败：${shortError(message)}") }
            endAfterSpeech = true
            if (!anySpeechEnqueued) {
                enqueueSentences(listOf("抱歉，请求失败了，请检查网络或模型设置。"))
            }
        } else if (!anySpeechEnqueued) {
            enqueueSentences(listOf("回答已显示在屏幕上。"))
        }
        tts?.streamFinished()
    }

    private fun startFollowUpListening() {
        endAfterSpeech = false
        postSpeechAction = null
        promptOnly = false
        followUpListening = true
        startListeningInternal(
            followUp = true,
            timeoutMs = VoiceSessionRules.followUpTimeoutMs(_uiState.value.followUpTimeoutSec),
            notice = null,
        )
    }

    /** 唤醒宽限窗口内没有继续说话：用本地人设短句回应，然后进入正常聆听。 */
    private fun speakWakeReply() {
        dbg("speakWakeReply")
        val settings = cachedSettings
        if (settings == null || !settings.wakeReplyEnabled) {
            scheduleTimeout(TimerKind.NO_SPEECH, VoiceSessionRules.NO_SPEECH_TIMEOUT_MS)
            return
        }
        val reply = PersonaCatalog.wakeReplyFor(settings.personaId)
        if (tts == null || _uiState.value.ttsReady == false) {
            // 系统 TTS 不可用：跳过唤醒回应，直接进入正常聆听
            scheduleTimeout(TimerKind.NO_SPEECH, VoiceSessionRules.NO_SPEECH_TIMEOUT_MS)
            return
        }
        cancelTimer()
        wakeReplyInProgress = true
        promptOnly = false
        endAfterSpeech = false
        turnSentences.clear()
        turnSentences.add(reply.text)
        ttsCurrentIndex = 0
        clearInterruptedSpeech()
        chunker.reset()
        resetBargeState()
        ttsTextWindow = ""
        tts?.beginTurn()
        lastSpeechStyle = reply.style
        updateState {
            it.copy(
                phase = VoicePhase.SPEAKING,
                isFollowUp = false,
                partialTranscript = "",
                notice = reply.text,
                error = null,
                speechStyle = reply.style,
            )
        }
        tts?.speak(reply.text, reply.style)
        appendTtsWindow(reply.text)
        tts?.streamFinished()
        scheduleTimeout(TimerKind.PROMPT, VoiceSessionRules.PROMPT_FALLBACK_MS)
    }

    private fun speakPromptAndReturnToIdle(text: String, notice: String) {
        cancelTimer()
        // 播放提示语同样先申请 duck 焦点压低其他媒体（未成功也继续提示，结束后统一释放）
        audioFocus?.request()
        promptOnly = true
        wakeReplyInProgress = false
        endAfterSpeech = false
        turnSentences.clear()
        turnSentences.add(text)
        ttsCurrentIndex = 0
        clearInterruptedSpeech()
        chunker.reset()
        updateState {
            it.copy(
                phase = VoicePhase.SPEAKING,
                isFollowUp = false,
                partialTranscript = "",
                notice = notice,
                error = null,
            )
        }
        resetBargeState()
        tts?.beginTurn()
        tts?.speak(text, SpeechStyle.WARM)
        tts?.streamFinished()
        scheduleTimeout(TimerKind.PROMPT, VoiceSessionRules.PROMPT_FALLBACK_MS)
    }

    private fun handleTtsReady(ok: Boolean, message: String?) {
        if (!serviceActive) return
        updateState {
            it.copy(
                ttsReady = ok,
                ttsError = if (ok) null else message,
            )
        }
    }

    private fun handleTtsError(message: String) {
        if (!serviceActive) return
        dbg("ttsError wake=$wakeReplyInProgress postAction=${postSpeechAction != null}")
        updateState {
            it.copy(
                ttsReady = false,
                ttsError = message,
            )
        }
        val phase = _uiState.value.phase
        if (wakeReplyInProgress) {
            // 唤醒回应播报失败：跳过回应，直接进入聆听继续对话
            wakeReplyInProgress = false
            if (sessionConversationId != null && phase == VoicePhase.SPEAKING) {
                startListeningInternal(
                    followUp = false,
                    timeoutMs = VoiceSessionRules.NO_SPEECH_TIMEOUT_MS,
                    notice = null,
                )
            } else {
                endSessionToIdle(notice = message, keepNotice = true)
            }
            return
        }
        if (postSpeechAction != null && (phase == VoicePhase.THINKING || phase == VoicePhase.SPEAKING)) {
            // 设备指令确认语播报失败也要继续执行动作（如调起高德/音乐 App）
            val action = postSpeechAction
            postSpeechAction = null
            llmTurnGen++
            chatJob?.cancel()
            chatJob = null
            runCatching { action?.invoke() }
            endSessionToIdle(notice = message, keepNotice = true)
            return
        }
        if (phase == VoicePhase.THINKING || phase == VoicePhase.SPEAKING) {
            llmTurnGen++
            chatJob?.cancel()
            chatJob = null
            endSessionToIdle(notice = message, keepNotice = true)
        }
    }

    private fun handleTtsAllDone() {
        if (!serviceActive) return
        dbg("ttsAllDone wake=$wakeReplyInProgress promptOnly=$promptOnly endAfter=$endAfterSpeech phase=${_uiState.value.phase}")
        if (wakeReplyInProgress) {
            wakeReplyInProgress = false
            startListeningInternal(
                followUp = false,
                timeoutMs = VoiceSessionRules.NO_SPEECH_TIMEOUT_MS,
                notice = null,
            )
            return
        }
        if (promptOnly) {
            promptOnly = false
            endSessionToIdle(keepNotice = true)
            return
        }
        val phase = _uiState.value.phase
        if (phase != VoicePhase.SPEAKING && phase != VoicePhase.THINKING) return
        if (endAfterSpeech) {
            val action = postSpeechAction
            postSpeechAction = null
            runCatching { action?.invoke() }
            endSessionToIdle(keepNotice = true)
            return
        }
        startFollowUpListening()
    }

    // ---------- 打断 / 暂停 / 结束 ----------

    private fun handleInterrupt() {
        dbg("interrupt phase=${_uiState.value.phase}")
        when (_uiState.value.phase) {
            VoicePhase.THINKING -> {
                llmTurnGen++
                chatJob?.cancel()
                chatJob = null
                tts?.stop()
                endSessionToIdle()
            }
            VoicePhase.SPEAKING -> {
                llmTurnGen++
                chatJob?.cancel()
                chatJob = null
                tts?.stop()
                chunker.reset()
                promptOnly = false
                wakeReplyInProgress = false
                endAfterSpeech = false
                postSpeechAction = null
                if (sessionConversationId == null) {
                    endSessionToIdle()
                    return
                }
                resetBargeState()
                bargeEchoWindow = ""
                ttsTextWindow = ""
                utteranceFromBargeIn = false
                startListeningInternal(
                    followUp = true,
                    timeoutMs = VoiceSessionRules.followUpTimeoutMs(_uiState.value.followUpTimeoutSec),
                    notice = "已打断，请继续说",
                )
            }
            VoicePhase.RECOGNIZING -> {
                invalidateAsrJob()
                runCatching { asrEngine?.cancel() }
                tts?.stop()
                endSessionToIdle()
            }
            VoicePhase.LISTENING -> endSessionToIdle()
            VoicePhase.PAUSED -> handleResume()
            else -> Unit
        }
    }

    private fun handleResume() {
        if (!serviceActive || _uiState.value.phase != VoicePhase.PAUSED) return
        val ok = audioFocus?.request() ?: false
        if (!ok) {
            updateState { it.copy(notice = "音频仍被其他应用占用，请稍后再试") }
            return
        }
        runCatching { wakeEngine?.reset() }
        updateState {
            it.copy(
                phase = VoicePhase.IDLE,
                notice = null,
                error = null,
                isFollowUp = false,
                partialTranscript = "",
                userEmotion = UserEmotion.NEUTRAL,
                speechStyle = SpeechStyle.WARM,
            )
        }
        mediaCheckCounter = 0
        refreshOtherAudioPlaying()
    }

    private fun handleFocusLost(permanent: Boolean) {
        if (!serviceActive) return
        val phase = _uiState.value.phase
        if (phase != VoicePhase.LISTENING && phase != VoicePhase.RECOGNIZING &&
            phase != VoicePhase.THINKING && phase != VoicePhase.SPEAKING
        ) return
        cancelTimer()
        llmTurnGen++
        chatJob?.cancel()
        chatJob = null
        invalidateAsrJob()
        invalidateWakeVerify()
        tts?.stop()
        runCatching { asrEngine?.cancel() }
        runCatching { vad?.reset() }
        chunker.reset()
        promptOnly = false
        endAfterSpeech = false
        sessionConversationId = null
        resetTurnState() // 同时重置 wakeReplyInProgress
        restoreCommunicationMode()
        if (permanent) {
            runCatching { audioFocus?.abandon() }
        }
        updateState {
            it.copy(
                phase = VoicePhase.PAUSED,
                isFollowUp = false,
                partialTranscript = "",
                notice = "音频被其他应用占用，已暂停",
                userEmotion = UserEmotion.NEUTRAL,
                speechStyle = SpeechStyle.WARM,
            )
        }
    }

    private fun handleFocusGained() {
        if (!serviceActive || _uiState.value.phase != VoicePhase.PAUSED) return
        runCatching { wakeEngine?.reset() }
        updateState {
            it.copy(
                phase = VoicePhase.IDLE,
                notice = null,
                isFollowUp = false,
                partialTranscript = "",
                userEmotion = UserEmotion.NEUTRAL,
                speechStyle = SpeechStyle.WARM,
            )
        }
        mediaCheckCounter = 0
        refreshOtherAudioPlaying()
    }

    private fun endSessionToIdle(notice: String? = null, keepNotice: Boolean = false) {
        dbg("endSession phase=${_uiState.value.phase} notice=$notice")
        cancelTimer()
        runCatching { audioFocus?.abandon() }
        invalidateAsrJob()
        invalidateWakeVerify()
        runCatching { asrEngine?.cancel() }
        runCatching { vad?.reset() }
        runCatching { wakeEngine?.reset() }
        llmTurnGen++
        chatJob?.cancel()
        chatJob = null
        tts?.stop()
        chunker.reset()
        resetTurnState()
        restoreCommunicationMode()
        val endedSessionId = sessionConversationId
        sessionConversationId = null
        hadSpeech = false
        utteranceMs = 0
        silenceMs = 0
        followUpListening = false
        promptOnly = false
        endAfterSpeech = false
        anySpeechEnqueued = false
        // 整次唤醒没有任何消息时，丢弃这个空会话
        if (endedSessionId != null) {
            chatRepository.discardSessionIfEmpty(endedSessionId)
        }
        val finalNotice = if (keepNotice) (notice ?: _uiState.value.notice) else notice
        updateState {
            it.copy(
                phase = VoicePhase.IDLE,
                isFollowUp = false,
                partialTranscript = "",
                notice = finalNotice,
                error = if (keepNotice) it.error else null,
                lastUserText = null,
                assistantPartial = "",
                userEmotion = UserEmotion.NEUTRAL,
                speechStyle = SpeechStyle.WARM,
            )
        }
        // 回到待唤醒：重新检测其他音频并按需切换 KWS 灵敏度
        mediaCheckCounter = 0
        refreshOtherAudioPlaying()
        if (asrNeedsReload) {
            applyAsrReload()
        }
    }

    // ---------- 定时器 ----------

    private fun scheduleTimeout(kind: TimerKind, delayMs: Long) {
        cancelTimer()
        val seq = ++timerSeq
        activeTimer = scheduler.schedule(
            { audioExecutor.execute { handleTimeout(seq, kind) } },
            delayMs,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun cancelTimer() {
        timerSeq++
        activeTimer?.cancel(false)
        activeTimer = null
    }

    private fun handleTimeout(seq: Long, kind: TimerKind) {
        if (!serviceActive || seq != timerSeq) return
        activeTimer = null
        dbg("timeout kind=$kind phase=${_uiState.value.phase} hadSpeech=$hadSpeech")
        when (kind) {
            TimerKind.WAKE_GRACE -> {
                if (_uiState.value.phase == VoicePhase.LISTENING && !hadSpeech) {
                    speakWakeReply()
                }
            }
            TimerKind.PROMPT -> {
                if (wakeReplyInProgress) {
                    // 唤醒回应回调丢失兜底：跳过回应直接进入聆听
                    wakeReplyInProgress = false
                    tts?.stop()
                    if (sessionConversationId != null) {
                        startListeningInternal(
                            followUp = false,
                            timeoutMs = VoiceSessionRules.NO_SPEECH_TIMEOUT_MS,
                            notice = null,
                        )
                    } else {
                        endSessionToIdle(keepNotice = true)
                    }
                } else if (promptOnly || _uiState.value.phase == VoicePhase.SPEAKING) {
                    promptOnly = false
                    tts?.stop()
                    endSessionToIdle(keepNotice = true)
                }
            }
            TimerKind.NO_SPEECH, TimerKind.FOLLOW_UP -> {
                if (_uiState.value.phase == VoicePhase.LISTENING && !hadSpeech) {
                    val recentFrames = VoiceSessionRules.RECENT_VOICE_WINDOW_MS / VoiceSessionRules.FRAME_MS
                    val hadRecentVoice = lastVoiceActivityFrame > 0 && (frameCounter - lastVoiceActivityFrame) <= recentFrames
                    if (VoiceSessionRules.shouldExtendTimeout(hadSpeech, hadRecentVoice, timeoutExtensions)) {
                        timeoutExtensions++
                        dbg("extendListening kind=$kind n=$timeoutExtensions")
                        scheduleTimeout(kind, VoiceSessionRules.TIMEOUT_EXTEND_MS)
                    } else {
                        tts?.stop()
                        endSessionToIdle()
                    }
                }
            }
        }
    }

    // ---------- 工具 ----------

    private fun updateState(block: (VoiceUiState) -> VoiceUiState) {
        val next = block(_uiState.value)
        _uiState.value = next.copy(
            serviceRunning = serviceActive,
            statusText = VoiceSessionRules.statusText(next),
        )
    }

    private fun shortError(message: String): String {
        val oneLine = message.replace(Regex("\\s+"), " ").trim()
        return if (oneLine.length > 28) oneLine.take(28) + "…" else oneLine
    }

    /**
     * 回填的 pre-roll 可能带有唤醒词尾音（如「小助手」）或完整唤醒词；
     * 只剥离完整唤醒词或以至少 2 字结尾的唤醒词后缀，避免误伤「手机」等正常开头。
     */
    private fun stripWakePrefix(raw: String): String {
        val wake = (loadedWakeWord?.text ?: cachedSettings?.activeWakeWord()?.text ?: DEFAULT_WAKE_WORD.text)
            .filter { it.isLetterOrDigit() }
        val compact = raw.filter { it.isLetterOrDigit() }
        if (wake.isEmpty() || compact.isEmpty()) return raw
        if (compact.startsWith(wake)) return compact.removePrefix(wake)
        for (len in minOf(wake.length - 1, compact.length - 1) downTo 2) {
            val suffix = wake.takeLast(len)
            if (compact.startsWith(suffix)) {
                val rest = compact.removePrefix(suffix)
                if (rest.length >= 2) return rest
            }
        }
        // 只剩最后一个字与唤醒词尾音重合时，仅当剩余内容像指令/问题才剥离（避免误伤「手机…」）
        val lastChar = wake.takeLast(1)
        if (compact.length >= 3 && compact.startsWith(lastChar)) {
            val rest = compact.removePrefix(lastChar)
            if (deviceCommandParser.looksLikeCandidate(rest) || QUESTION_START_HINTS.any { rest.startsWith(it) }) return rest
        }
        return raw
    }

    private fun dbg(msg: String) {
        if (BuildConfig.DEBUG) runCatching { Log.d("VoiceCtrl", msg) }
    }

    private companion object {
        /** VAD 的最低帧峰值，过滤 AEC 消除后/静音段里的近零帧。 */
        const val VOICE_MIN_PEAK = 0.002f
        /** 播报阶段全双工打断的最低帧峰值（叠加自适应底噪门限）。 */
        const val BARGE_MIN_PEAK = 0.006f
        /** 新聆听开始后忽略 VAD 的帧数（8 帧 = 256ms，避开 TTS 尾音/回声残留）。 */
        const val LISTEN_IGNORE_FRAMES = 8
        /** 聆听开始但尚未检测到人声时保留的短预卷帧数（约 320ms），避免等待静音挤占 ASR 缓冲。 */
        const val LISTEN_PRE_ROLL_FRAMES = 10
        /** RECOGNIZING 期间最多缓存的续说音频帧数（约 5s）。 */
        const val REC_EXTRA_MAX_FRAMES = 160
        /** IDLE 唤醒前保留的音频帧数（64 帧 = 2048ms），用于媒体唤醒确认与回填 KWS 解码延迟期间的提问开头。 */
        const val WAKE_PRE_ROLL_FRAMES = 64
        private val QUESTION_START_HINTS = listOf(
            "今天", "明天", "后天", "现在", "天气", "几", "帮我", "请", "你", "我",
        )
        /** 最近送入 TTS 的文本窗口长度，用于打断后的残余回声校验。 */
        const val TTS_TEXT_WINDOW_MAX = 160
    }
}
