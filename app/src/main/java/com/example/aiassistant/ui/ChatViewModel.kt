package com.example.aiassistant.ui

import android.app.Application
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.aiassistant.AppContainer
import com.example.aiassistant.data.repository.ActiveStream
import com.example.aiassistant.data.repository.ChatRepository
import com.example.aiassistant.data.repository.ChatSession
import com.example.aiassistant.data.repository.SendResult
import com.example.aiassistant.data.settings.SettingsRepository
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.Attachment
import com.example.aiassistant.domain.model.ChatMessage
import com.example.aiassistant.domain.model.ConversationSource
import com.example.aiassistant.domain.model.MessageSource
import com.example.aiassistant.voice.VoiceSessionController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val app: Application,
    private val container: AppContainer,
) : ViewModel() {
    private val repo: ChatRepository = container.chatRepository
    private val settingsRepository: SettingsRepository = container.settingsRepository
    private val voiceController: VoiceSessionController = container.voiceController

    /** 唯一当前会话（纯内存，不落库）。 */
    val session: StateFlow<ChatSession?> = repo.session

    val settings: StateFlow<AppSettings?> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val messages: StateFlow<List<ChatMessage>> = session
        .map { it?.messages.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeStream: StateFlow<ActiveStream?> = combine(session, repo.activeStreams) { s, map ->
        s?.let { map[it.id] }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val isStreaming: StateFlow<Boolean> = combine(session, repo.activeStreams) { s, map ->
        s != null && map.containsKey(s.id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _draftAttachments = MutableStateFlow<List<Attachment>>(emptyList())
    val draftAttachments: StateFlow<List<Attachment>> = _draftAttachments.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val jobs = HashMap<String, Job>()

    fun clearMessage() {
        _message.value = null
    }

    private fun toast(text: String) {
        _message.value = text
    }

    /** 开始新对话：结束正在进行的语音会话与生成，清空当前内存会话并回到空白状态。 */
    fun newConversation() {
        voiceController.cancelSession()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        discardDraftsNow()
        // 保留一个空白的新会话壳，标题在首条消息后生成
        repo.startNewSession(source = ConversationSource.TEXT)
        _message.value = "已开始新对话，之前的对话不会被保存"
    }

    private fun discardDraftsNow() {
        val drafts = _draftAttachments.value
        if (drafts.isEmpty()) return
        _draftAttachments.value = emptyList()
        drafts.forEach { runCatching { repo.deleteAttachment(it) } }
    }

    /** 返回 true 表示消息已受理（输入框可以清空）；false 表示被校验拦下或正在生成。 */
    fun send(text: String): Boolean {
        val clean = text.trim()
        val attachments = _draftAttachments.value
        if (clean.isEmpty() && attachments.isEmpty()) return false
        val existing = session.value
        val appSettings = settings.value
        val profile = appSettings?.effectiveProfile(existing?.profileId)
        if (profile == null) {
            toast("请先在设置中添加并选择 AI 模型；天气问答也需要模型")
            return false
        }
        if (attachments.isNotEmpty() && !profile.supportsVision) {
            toast("当前模型未开启“支持视觉”，请切换模型或在模型设置中开启")
            return false
        }
        val current = existing ?: repo.startNewSession(source = ConversationSource.TEXT)
        if (repo.isStreaming(current.id)) return false
        _draftAttachments.value = emptyList()
        launchReply(current.id) {
            repo.sendUserMessage(
                conversationId = current.id,
                text = clean,
                attachments = attachments,
                source = MessageSource.TEXT,
            )
        }
        return true
    }

    fun regenerate() {
        val current = session.value ?: return
        if (repo.isStreaming(current.id)) return
        launchReply(current.id) { repo.regenerateLast(current.id) }
    }

    private fun launchReply(conversationId: String, block: suspend () -> SendResult) {
        val job = viewModelScope.launch {
            try {
                val result = block()
                if (result is SendResult.Failed && result.assistantMessageId == null) {
                    _message.value = result.message
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "生成失败：${e.message ?: e.javaClass.simpleName}"
            } finally {
                jobs.remove(conversationId)
            }
        }
        jobs[conversationId] = job
    }

    fun stop() {
        val conversationId = session.value?.id ?: return
        val job = jobs[conversationId]
        if (job != null) {
            job.cancel()
            return
        }
        // 流式任务来自语音助手（同一会话）时，让语音控制器打断
        val voice = voiceController.uiState.value
        if (voice.conversationId == conversationId && voice.serviceRunning) {
            voiceController.interrupt()
        }
    }

    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val current = _draftAttachments.value.toMutableList()
            if (current.size >= MAX_IMAGES) {
                toast("每条消息最多添加 $MAX_IMAGES 张图片")
                return@launch
            }
            for (uri in uris) {
                if (current.size >= MAX_IMAGES) {
                    toast("每条消息最多添加 $MAX_IMAGES 张图片")
                    break
                }
                val result = repo.importImage(uri)
                result.onSuccess { attachment ->
                    current += attachment
                    _draftAttachments.value = current.toList()
                }.onFailure { e ->
                    toast("图片读取失败：${e.message ?: "无法解码"}")
                }
            }
        }
    }

    fun removeDraftAttachment(attachment: Attachment) {
        _draftAttachments.value = _draftAttachments.value.filterNot { it == attachment }
        runCatching { repo.deleteAttachment(attachment) }
    }

    fun setProfile(profileId: String) {
        val current = session.value ?: repo.startNewSession(source = ConversationSource.TEXT)
        if (repo.isStreaming(current.id)) {
            toast("正在生成回复，请稍后再切换模型")
            return
        }
        repo.setSessionProfile(current.id, profileId)
    }

    fun setSystemPrompt(text: String) {
        val current = session.value ?: repo.startNewSession(source = ConversationSource.TEXT)
        repo.setSessionSystemPrompt(current.id, text)
        toast(if (text.isBlank()) "已恢复使用全局系统提示词" else "已保存本会话的系统提示词")
    }

    fun showMessage(text: String) {
        toast(text)
    }

    /** 系统文件选择器不可用时的导出回退：保存到 App 专属文档目录。 */
    fun exportMarkdownToLocalFile() {
        viewModelScope.launch {
            try {
                val md = withContext(Dispatchers.IO) { container.exportManager.currentMarkdown() }
                if (md == null) {
                    toast("当前没有可导出的对话")
                    return@launch
                }
                val dir = app.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                    ?: File(app.filesDir, "exports").apply { mkdirs() }
                val file = File(dir, "ai-chat-${com.example.aiassistant.util.TimeFormat.fileStamp()}.md")
                withContext(Dispatchers.IO) {
                    FileOutputStream(file, false).use { out ->
                        out.write(md.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
                toast("已保存到 ${file.absolutePath}")
            } catch (e: Exception) {
                toast("导出失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun exportMarkdown(uri: Uri) {
        viewModelScope.launch {
            try {
                val md = withContext(Dispatchers.IO) { container.exportManager.currentMarkdown() }
                if (md == null) {
                    toast("当前没有可导出的对话")
                    return@launch
                }
                val ok = withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(md.toByteArray(Charsets.UTF_8))
                        out.flush()
                        true
                    } ?: false
                }
                toast(if (ok) "当前会话 Markdown 导出成功" else "无法写入所选文件")
            } catch (e: Exception) {
                toast("导出失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    override fun onCleared() {
        jobs.values.forEach { it.cancel() }
        discardDraftsNow()
        super.onCleared()
    }

    companion object {
        const val MAX_IMAGES = 4
    }
}
