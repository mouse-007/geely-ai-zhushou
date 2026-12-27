package com.example.aiassistant.ui

import android.app.Application
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.aiassistant.AppContainer
import com.example.aiassistant.data.config.AppConfigFile
import com.example.aiassistant.data.config.AppConfigFileCodec
import com.example.aiassistant.data.config.ConfigParseResult
import com.example.aiassistant.data.remote.ConnectionTestResult
import com.example.aiassistant.data.settings.SettingsRepository
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.ModelProfile
import com.example.aiassistant.domain.model.PromptTemplate
import com.example.aiassistant.domain.model.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

sealed interface ProfileTestState {
    data object Testing : ProfileTestState
    data class Done(val result: ConnectionTestResult) : ProfileTestState
}

class SettingsViewModel(
    private val app: Application,
    private val container: AppContainer,
) : ViewModel() {
    private val repo: SettingsRepository = container.settingsRepository

    val settings: StateFlow<AppSettings?> = repo.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _testStates = MutableStateFlow<Map<String, ProfileTestState>>(emptyMap())
    val testStates: StateFlow<Map<String, ProfileTestState>> = _testStates.asStateFlow()

    private val _importPreview = MutableStateFlow<AppConfigFile?>(null)
    val importPreview: StateFlow<AppConfigFile?> = _importPreview.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun clearMessage() {
        _message.value = null
    }

    private fun toast(text: String) {
        _message.value = text
    }

    fun showMessage(text: String) {
        toast(text)
    }

    // ---------- 模型配置 ----------

    fun saveProfile(profile: ModelProfile, makeDefault: Boolean) {
        viewModelScope.launch {
            repo.saveProfile(profile, makeDefault)
            toast("已保存模型配置「${profile.name}」")
        }
    }

    fun deleteProfile(id: String) {
        viewModelScope.launch {
            repo.deleteProfile(id)
            _testStates.value = _testStates.value - id
            toast("已删除模型配置")
        }
    }

    fun setDefaultProfile(id: String) {
        viewModelScope.launch {
            repo.setDefaultProfile(id)
            toast("已设为默认模型")
        }
    }

    fun testProfile(profile: ModelProfile) {
        if (profile.id.isBlank()) return
        if (_testStates.value[profile.id] == ProfileTestState.Testing) return
        _testStates.value = _testStates.value + (profile.id to ProfileTestState.Testing)
        viewModelScope.launch {
            val result = container.openAiClient.testConnection(profile)
            _testStates.value = _testStates.value + (profile.id to ProfileTestState.Done(result))
        }
    }

    fun clearTestResult(id: String) {
        _testStates.value = _testStates.value - id
    }

    // ---------- 提示词 ----------

    fun setDefaultSystemPrompt(text: String) {
        viewModelScope.launch {
            repo.setDefaultSystemPrompt(text)
            toast("已保存全局系统提示词")
        }
    }

    fun setVoiceSystemPrompt(text: String) {
        viewModelScope.launch {
            repo.setVoiceSystemPrompt(text)
            toast("已保存语音回答风格")
        }
    }

    fun saveTemplate(template: PromptTemplate) {
        viewModelScope.launch {
            repo.saveTemplate(template)
            toast("已保存提示词模板")
        }
    }

    fun deleteTemplate(id: String) {
        viewModelScope.launch {
            repo.deleteTemplate(id)
            toast("已删除提示词模板")
        }
    }

    // ---------- 语音与外观 ----------

    fun setFollowUpTimeout(sec: Int) {
        viewModelScope.launch { repo.setFollowUpTimeout(sec) }
    }

    fun setTtsRate(rate: Float) {
        viewModelScope.launch { repo.setTtsRate(rate) }
    }

    fun setFullDuplexEnabled(enabled: Boolean) {
        viewModelScope.launch { repo.setFullDuplexEnabled(enabled) }
    }

    fun setPersonaId(id: String) {
        viewModelScope.launch { repo.setPersonaId(id) }
    }

    fun setEmotionEnabled(enabled: Boolean) {
        viewModelScope.launch { repo.setEmotionEnabled(enabled) }
    }

    fun setWakeReplyEnabled(enabled: Boolean) {
        viewModelScope.launch { repo.setWakeReplyEnabled(enabled) }
    }

    fun setMusicAppId(id: String) {
        viewModelScope.launch { repo.setMusicAppId(id) }
    }

    fun setAmapWebKey(key: String) {
        viewModelScope.launch {
            repo.setAmapWebKey(key)
            toast(if (key.isBlank()) "已清除高德 Web 服务 Key" else "已保存高德 Web 服务 Key")
        }
    }

    fun setOverlayEnabled(enabled: Boolean) {
        viewModelScope.launch { repo.setOverlayEnabled(enabled) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { repo.setThemeMode(mode) }
    }

    // ---------- 配置文件（全部模型配置 + 高德 Key） ----------

    fun exportConfig(uri: Uri) {
        viewModelScope.launch {
            try {
                val current = repo.settings.first()
                val text = AppConfigFileCodec.encode(current)
                withContext(Dispatchers.IO) { writeConfigText(uri, text) }
                toast("已导出 ${current.profiles.size} 个模型配置（含明文密钥，请妥善保管）")
            } catch (e: Exception) {
                toast("导出失败：${e.message ?: "无法写入文件"}")
            }
        }
    }

    /** 系统文件选择器不可用时的导出回退：直接写入 App 专属文档目录（无需存储权限）。 */
    fun exportConfigToLocalFile() {
        viewModelScope.launch {
            try {
                val current = repo.settings.first()
                val text = AppConfigFileCodec.encode(current)
                val dir = app.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                    ?: File(app.filesDir, "exports").apply { mkdirs() }
                val file = File(dir, "ai-assistant-config.json")
                withContext(Dispatchers.IO) { writeFileText(file, text) }
                toast("已保存到 ${file.absolutePath}（含明文密钥，请妥善保管）")
            } catch (e: Exception) {
                toast("导出失败：${e.message ?: "无法写入文件"}")
            }
        }
    }

    fun loadConfigForImport(uri: Uri) {
        viewModelScope.launch {
            // 读取与 JSON 解析都放到 IO 线程；runCatching 同时兜底 StackOverflowError 等异常输入
            val result = withContext(Dispatchers.IO) {
                runCatching { AppConfigFileCodec.decode(readConfigText(uri)) }
            }
            result.fold(
                onSuccess = { parsed ->
                    when (parsed) {
                        is ConfigParseResult.Ok -> _importPreview.value = parsed.config
                        is ConfigParseResult.Error -> toast("导入失败：${parsed.message}")
                    }
                },
                onFailure = { e ->
                    toast("读取配置文件失败：${e.message ?: "无法读取所选文件"}")
                },
            )
        }
    }

    fun dismissImportPreview() {
        _importPreview.value = null
    }

    fun confirmImportConfig(config: AppConfigFile) {
        _importPreview.value = null
        viewModelScope.launch {
            try {
                applyConfigInternal(config)
            } catch (e: Exception) {
                toast("导入失败：${e.message ?: "未知错误"}")
            }
        }
    }

    private suspend fun applyConfigInternal(config: AppConfigFile) {
        val existing = repo.settings.first().profiles
        val imported = AppConfigFileCodec.buildProfiles(config, existing)
        repo.replaceProfiles(imported.profiles, imported.defaultProfileId)
        val amapKey = config.amapWebKey
        if (amapKey != null) repo.setAmapWebKey(amapKey)
        val activeIds = imported.profiles.map { it.id }.toSet()
        _testStates.value = _testStates.value.filterKeys { it in activeIds }
        val amapNote = when {
            amapKey == null -> "，高德 Key 保持不变"
            amapKey.isEmpty() -> "，已清除高德 Key"
            else -> "，已更新高德 Key"
        }
        toast("已导入 ${imported.profiles.size} 个模型配置，默认模型：${config.defaultModel.name}$amapNote")
    }

    private fun readConfigText(uri: Uri): String {
        val file = if (uri.scheme == "file") uri.path?.let { File(it) } else null
        val input = if (file != null) {
            if (!file.isFile) throw IOException("文件不存在或不可读")
            FileInputStream(file)
        } else {
            app.contentResolver.openInputStream(uri) ?: throw IOException("无法打开所选文件")
        }
        input.use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var total = 0
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_CONFIG_FILE_BYTES) throw IOException("配置文件过大（超过 64KB）")
                out.write(buffer, 0, n)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun writeConfigText(uri: Uri, text: String) {
        if (uri.scheme == "file") {
            val path = uri.path ?: throw IOException("文件路径无效")
            writeFileText(File(path), text)
            return
        }
        val output = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("无法写入所选文件")
        output.use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    }

    private fun writeFileText(file: File, text: String) {
        file.parentFile?.mkdirs()
        FileOutputStream(file, false).use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    }

    private companion object {
        const val MAX_CONFIG_FILE_BYTES = 64 * 1024
    }
}
