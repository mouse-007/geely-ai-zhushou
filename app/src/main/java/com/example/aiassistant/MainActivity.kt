package com.example.aiassistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.aiassistant.domain.model.ThemeMode
import com.example.aiassistant.ui.AppRoot
import com.example.aiassistant.ui.AppViewModelFactory
import com.example.aiassistant.ui.ChatViewModel
import com.example.aiassistant.ui.SettingsViewModel
import com.example.aiassistant.ui.VoiceViewModel
import com.example.aiassistant.ui.theme.AIAssistantTheme
import com.example.aiassistant.voice.VoiceAssistantService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val container: AppContainer
        get() = (application as App).container
    private val openVoiceTick = MutableStateFlow(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        consumeOpenVoice(intent)
        enableEdgeToEdge()
        setContent {
            val factory = remember { AppViewModelFactory(application, container) }
            val voiceVm: VoiceViewModel = viewModel(factory = factory)
            val chatVm: ChatViewModel = viewModel(factory = factory)
            val settingsVm: SettingsViewModel = viewModel(factory = factory)
            val settings by settingsVm.settings.collectAsStateWithLifecycle()
            val darkTheme = when (settings?.themeMode ?: ThemeMode.SYSTEM) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            AIAssistantTheme(darkTheme = darkTheme) {
                AppRoot(
                    voiceVm = voiceVm,
                    chatVm = chatVm,
                    settingsVm = settingsVm,
                    openVoiceTick = openVoiceTick,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 用户希望语音唤醒保持开启时：App 回到前台且服务未运行（例如重启手机后首次打开）则自动恢复。
        val c = container
        lifecycleScope.launch {
            val settings = runCatching { c.settingsRepository.settings.first() }.getOrNull() ?: return@launch
            val hasMic = ContextCompat.checkSelfPermission(
                this@MainActivity,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (settings.wakeEnabled && hasMic) {
                // 未运行则恢复语音唤醒；已在运行则刷新前台服务类型（例如刚授予 GPS 精确位置后补上 location 类型）
                runCatching { VoiceAssistantService.start(this@MainActivity) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeOpenVoice(intent)
    }

    /** 点击通知或顶部浮窗打开 App 时切到「语音」页。 */
    private fun consumeOpenVoice(intent: Intent?) {
        if (intent?.getBooleanExtra(VoiceAssistantService.EXTRA_OPEN_VOICE, false) == true) {
            intent.removeExtra(VoiceAssistantService.EXTRA_OPEN_VOICE)
            openVoiceTick.value = openVoiceTick.value + 1
        }
    }
}
