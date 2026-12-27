package com.example.aiassistant.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.aiassistant.AppContainer
import com.example.aiassistant.data.repository.ActiveStream
import com.example.aiassistant.data.settings.SettingsRepository
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.WakeWord
import com.example.aiassistant.voice.VoiceAssistantService
import com.example.aiassistant.voice.SelfCheckItem
import com.example.aiassistant.voice.VoicePhase
import com.example.aiassistant.voice.VoiceSelfCheck
import com.example.aiassistant.voice.VoiceSessionController
import com.example.aiassistant.voice.VoiceUiState
import com.example.aiassistant.voice.kws.DraftResult
import com.example.aiassistant.voice.kws.TokenResult
import com.example.aiassistant.voice.kws.WakeWordDraft
import com.example.aiassistant.voice.kws.WakeWordPhraseParser
import com.example.aiassistant.voice.audio.AudioFocusHelper
import com.example.aiassistant.voice.model.SpeechModelManager
import com.example.aiassistant.voice.tts.SpeechSynthesizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

sealed interface AsrOpState {
    data object Idle : AsrOpState
    data class Downloading(val progress: Float) : AsrOpState
    /** progress 为压缩包已读取比例；无法获取压缩包大小时为 null（不确定进度）。 */
    data class Importing(val progress: Float?) : AsrOpState
}

sealed interface SelfCheckUiState {
    data object Idle : SelfCheckUiState
    data object Running : SelfCheckUiState
    data class Done(val items: List<SelfCheckItem>) : SelfCheckUiState
}

class VoiceViewModel(
    private val app: Application,
    private val container: AppContainer,
) : ViewModel() {
    private val settingsRepository: SettingsRepository = container.settingsRepository
    private val controller: VoiceSessionController = container.voiceController
    private val modelManager: SpeechModelManager = container.speechModelManager
    private val parser: WakeWordPhraseParser = container.wakeWordParser

    val voiceState: StateFlow<VoiceUiState> = controller.uiState
    val settings: StateFlow<AppSettings?> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val activeStreams: StateFlow<Map<String, ActiveStream>> = container.chatRepository.activeStreams

    private val _asrOp = MutableStateFlow<AsrOpState>(AsrOpState.Idle)
    val asrOp: StateFlow<AsrOpState> = _asrOp.asStateFlow()

    private val _asrFileReady = MutableStateFlow(modelManager.hasAsrModel())
    val asrFileReady: StateFlow<Boolean> = _asrFileReady.asStateFlow()

    private val _asrOutdated = MutableStateFlow(modelManager.hasOutdatedAsrModel())
    val asrOutdated: StateFlow<Boolean> = _asrOutdated.asStateFlow()

    private val _selfCheck = MutableStateFlow<SelfCheckUiState>(SelfCheckUiState.Idle)
    val selfCheck: StateFlow<SelfCheckUiState> = _selfCheck.asStateFlow()

    private val _ttsTesting = MutableStateFlow(false)
    val ttsTesting: StateFlow<Boolean> = _ttsTesting.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var downloadJob: Job? = null
    private var importJob: Job? = null

    fun clearMessage() {
        _message.value = null
    }

    private fun toast(text: String) {
        _message.value = text
    }

    fun refreshAsrFileReady() {
        _asrFileReady.value = modelManager.hasAsrModel()
        _asrOutdated.value = modelManager.hasOutdatedAsrModel()
    }

    // ---------- 唤醒服务开关 ----------

    fun enableWake() {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setWakeEnabled(true)
        }
        VoiceAssistantService.start(app)
    }

    fun disableWake() {
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setWakeEnabled(false)
        }
        VoiceAssistantService.stop(app)
    }

    fun interruptOrResume() {
        if (controller.uiState.value.phase == VoicePhase.PAUSED) controller.resume() else controller.interrupt()
    }

    /** 定位权限授予后调用：若语音唤醒服务正在运行，刷新前台服务类型以包含 location。 */
    fun refreshWakeServiceForLocation() {
        if (controller.uiState.value.serviceRunning) {
            runCatching { VoiceAssistantService.start(app) }
        }
    }

    // ---------- ASR 模型管理 ----------

    fun startAsrDownload() {
        if (_asrOp.value != AsrOpState.Idle) return
        _asrOp.value = AsrOpState.Downloading(0f)
        downloadJob = viewModelScope.launch {
            try {
                modelManager.downloadAsrModel { progress ->
                    _asrOp.value = AsrOpState.Downloading(progress)
                }
                refreshAsrFileReady()
                _asrOp.value = AsrOpState.Idle
                controller.onSpeechModelsChanged()
                toast("语音识别模型下载完成，已开始加载")
            } catch (e: CancellationException) {
                _asrOp.value = AsrOpState.Idle
                toast("已取消下载")
                throw e
            } catch (e: OutOfMemoryError) {
                _asrOp.value = AsrOpState.Idle
                toast("内存不足，语音识别模型下载/解压失败，请清理后台应用后重试")
            } catch (e: Exception) {
                _asrOp.value = AsrOpState.Idle
                toast("下载失败：${e.message ?: "请检查网络后重试"}")
            }
        }
    }

    fun cancelAsrDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun importAsrModel(uri: Uri) {
        if (_asrOp.value != AsrOpState.Idle) {
            toast("正在进行其他模型操作，请稍候")
            return
        }
        _asrOp.value = AsrOpState.Importing(null)
        importJob = viewModelScope.launch {
            try {
                modelManager.importAsrArchive(uri) { progress ->
                    _asrOp.value = AsrOpState.Importing(progress)
                }
                refreshAsrFileReady()
                _asrOp.value = AsrOpState.Idle
                controller.onSpeechModelsChanged()
                toast("语音识别模型导入成功")
            } catch (e: CancellationException) {
                _asrOp.value = AsrOpState.Idle
                throw e
            } catch (e: OutOfMemoryError) {
                _asrOp.value = AsrOpState.Idle
                toast("内存不足，语音识别模型导入失败，请清理后台应用或改用较小模型后重试")
            } catch (e: Exception) {
                _asrOp.value = AsrOpState.Idle
                toast("导入失败：${e.message ?: "压缩包无效"}")
            }
        }
    }

    fun deleteAsrModel() {
        if (_asrOp.value != AsrOpState.Idle) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                modelManager.deleteAsrModel()
                refreshAsrFileReady()
                controller.onSpeechModelsChanged()
                _message.value = "已删除语音识别模型"
            } catch (e: Exception) {
                _message.value = "删除失败：${e.message}"
            }
        }
    }

    // ---------- 自检 / TTS 测试 ----------

    fun runSelfCheck() {
        if (_selfCheck.value == SelfCheckUiState.Running) return
        if (controller.uiState.value.serviceRunning) {
            toast("请先关闭语音唤醒，再运行语音自检")
            return
        }
        _selfCheck.value = SelfCheckUiState.Running
        viewModelScope.launch {
            try {
                val items = container.voiceSelfCheck.run()
                _selfCheck.value = SelfCheckUiState.Done(items)
            } catch (e: CancellationException) {
                _selfCheck.value = SelfCheckUiState.Idle
                throw e
            } catch (e: Exception) {
                _selfCheck.value = SelfCheckUiState.Done(
                    listOf(SelfCheckItem("语音自检", false, "运行失败：${e.message ?: e.javaClass.simpleName}")),
                )
            }
        }
    }

    fun dismissSelfCheck() {
        if (_selfCheck.value != SelfCheckUiState.Running) _selfCheck.value = SelfCheckUiState.Idle
    }

    fun testTts() {
        if (_ttsTesting.value) return
        _ttsTesting.value = true
        val rate = settings.value?.ttsRate ?: 1.0f
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                // 测试播报同样压低其他媒体音量（duck），结束后释放
                val focus = AudioFocusHelper(app, onFocusLost = {}, onFocusGained = {})
                focus.request()
                val synth = SpeechSynthesizer(app)
                val done = CompletableDeferred<Pair<Boolean, String>>()
                synth.listener = object : SpeechSynthesizer.Listener {
                    override fun onTtsReady(ok: Boolean, message: String?) {
                        if (!ok) {
                            done.complete(false to (message ?: "语音播报初始化失败"))
                        } else {
                            synth.speak("你好，我是你的语音助手，语音播报测试正常")
                            synth.streamFinished()
                        }
                    }

                    override fun onTtsAllDone() {
                        done.complete(true to "测试播报完成")
                    }

                    override fun onTtsError(message: String) {
                        done.complete(false to message)
                    }
                }
                synth.setRate(rate)
                synth.initialize(rate)
                val r = withTimeoutOrNull(15_000) { done.await() }
                synth.shutdown()
                focus.abandon()
                r ?: (false to "系统语音播报超时，请检查手机的 TTS 引擎")
            }
            _ttsTesting.value = false
            toast(result.second)
        }
    }

    // ---------- 唤醒词管理 ----------

    fun analyzeWakeWord(text: String): DraftResult = parser.buildDraft(text)

    fun tokensFor(draft: WakeWordDraft): TokenResult = parser.tokensFor(draft)

    fun saveWakeWord(draft: WakeWordDraft, activate: Boolean = true) {
        val tokens = parser.tokensFor(draft)
        if (tokens is TokenResult.Error) {
            toast(tokens.message)
            return
        }
        val current = settings.value
        val existing = current?.wakeWords?.firstOrNull { it.text == draft.text }
        viewModelScope.launch {
            if (existing != null) {
                settingsRepository.saveWakeWord(existing, makeActive = activate)
                toast("唤醒词「${draft.text}」已存在，${if (activate) "已设为当前唤醒词" else "无需重复添加"}")
            } else {
                val word = WakeWord(
                    id = UUID.randomUUID().toString(),
                    text = draft.text,
                    pinyin = draft.readings,
                    createdAt = System.currentTimeMillis(),
                )
                settingsRepository.saveWakeWord(word, makeActive = activate)
                toast("已保存唤醒词「${draft.text}」${if (activate) "，立即生效" else ""}")
            }
        }
    }

    fun selectWakeWord(id: String) {
        val word = settings.value?.wakeWords?.firstOrNull { it.id == id }
        viewModelScope.launch {
            settingsRepository.setActiveWakeWord(id)
            if (word != null) toast("已切换唤醒词为「${word.text}」，立即生效")
        }
    }

    fun deleteWakeWord(id: String) {
        viewModelScope.launch {
            settingsRepository.deleteWakeWord(id)
            toast("已删除唤醒词")
        }
    }
}
