package com.example.aiassistant.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.aiassistant.ui.chat.ChatScreen
import com.example.aiassistant.ui.settings.SettingsScreen
import com.example.aiassistant.ui.voice.SelfCheckHost
import com.example.aiassistant.ui.voice.VoiceScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull

@Composable
fun AppRoot(
    voiceVm: VoiceViewModel,
    chatVm: ChatViewModel,
    settingsVm: SettingsViewModel,
    openVoiceTick: StateFlow<Int> = remember { MutableStateFlow(0) },
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val openVoice by openVoiceTick.collectAsStateWithLifecycle()
    LaunchedEffect(openVoice) {
        if (openVoice > 0) selectedTab = 0
    }

    // 用 collect 而非以消息为 key 的 LaunchedEffect：clearMessage() 把消息置空时不会取消正在显示的 Snackbar
    LaunchedEffect(Unit) {
        voiceVm.message.filterNotNull().collect { m ->
            voiceVm.clearMessage()
            snackbarHostState.showSnackbar(m, withDismissAction = true)
        }
    }
    LaunchedEffect(Unit) {
        chatVm.message.filterNotNull().collect { m ->
            chatVm.clearMessage()
            snackbarHostState.showSnackbar(m, withDismissAction = true)
        }
    }
    LaunchedEffect(Unit) {
        settingsVm.message.filterNotNull().collect { m ->
            settingsVm.clearMessage()
            snackbarHostState.showSnackbar(m, withDismissAction = true)
        }
    }

    BackHandler(enabled = selectedTab != 0) {
        selectedTab = 0
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Mic, contentDescription = null) },
                    label = { Text("语音") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.ChatBubbleOutline, contentDescription = null) },
                    label = { Text("对话") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    label = { Text("设置") },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (selectedTab) {
                0 -> VoiceScreen(
                    voiceVm = voiceVm,
                    settingsVm = settingsVm,
                    onOpenConversation = { selectedTab = 1 },
                    onOpenSettings = { selectedTab = 2 },
                )
                1 -> ChatScreen(
                    chatVm = chatVm,
                    settingsVm = settingsVm,
                    onOpenSettings = { selectedTab = 2 },
                )
                else -> SettingsScreen(
                    settingsVm = settingsVm,
                    voiceVm = voiceVm,
                )
            }
        }
    }

    SelfCheckHost(voiceVm = voiceVm)
}
