package com.example.aiassistant.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.DEFAULT_WAKE_WORD
import com.example.aiassistant.ui.AsrOpState
import com.example.aiassistant.ui.SettingsViewModel
import com.example.aiassistant.ui.VoiceViewModel
import com.example.aiassistant.ui.components.LocalFilePickerDialog
import com.example.aiassistant.ui.components.launchImportPicker
import com.example.aiassistant.ui.components.openOverlayPermissionSettings
import com.example.aiassistant.ui.components.rememberOverlayPermissionGranted
import com.example.aiassistant.util.ImportKind
import com.example.aiassistant.voice.UserEmotion
import com.example.aiassistant.voice.VoicePhase
import com.example.aiassistant.voice.VoiceUiState
import com.example.aiassistant.voice.label

@Composable
fun VoiceScreen(
    voiceVm: VoiceViewModel,
    settingsVm: SettingsViewModel,
    onOpenConversation: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val voiceState by voiceVm.voiceState.collectAsStateWithLifecycle()
    val settings by voiceVm.settings.collectAsStateWithLifecycle()
    val asrOp by voiceVm.asrOp.collectAsStateWithLifecycle()
    val asrFileReady by voiceVm.asrFileReady.collectAsStateWithLifecycle()
    val asrOutdated by voiceVm.asrOutdated.collectAsStateWithLifecycle()
    val activeStreams by voiceVm.activeStreams.collectAsStateWithLifecycle()
    val overlayGranted = rememberOverlayPermissionGranted()
    val context = LocalContext.current

    var showWakeSheet by remember { mutableStateOf(false) }
    var pendingEnable by remember { mutableStateOf(false) }
    var permissionNotice by remember { mutableStateOf<String?>(null) }
    var showLocalImportPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { voiceVm.refreshAsrFileReady() }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pendingEnable = false
        if (!granted) {
            permissionNotice = "未授予通知权限：语音唤醒仍可运行，但通知栏可能不显示“打断/停止”按钮"
        }
        voiceVm.enableWake()
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            pendingEnable = false
            permissionNotice = "需要麦克风权限才能开启语音唤醒"
            return@rememberLauncherForActivityResult
        }
        val needsNotification = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsNotification) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            pendingEnable = false
            permissionNotice = null
            voiceVm.enableWake()
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) voiceVm.importAsrModel(uri)
    }
    val importGetContentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) voiceVm.importAsrModel(uri)
    }

    fun launchAsrImport() {
        launchImportPicker(openDocument = importLauncher, getContent = importGetContentLauncher) {
            permissionNotice = "系统文件选择器不可用，已切换为内置文件选择"
            showLocalImportPicker = true
        }
    }

    fun requestEnable() {
        permissionNotice = null
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            pendingEnable = true
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val needsNotification = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsNotification) {
            pendingEnable = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            voiceVm.enableWake()
        }
    }

    val profile = settings?.effectiveProfile(null)
    val hasProfile = profile != null
    val activeWord = settings?.activeWakeWord()?.text ?: voiceState.wakeWord
    val asrReady = voiceState.asrModelReady
    val phase = voiceState.phase
    val isOn = voiceState.serviceRunning || pendingEnable
    val showSetup = !hasProfile || !asrFileReady || voiceState.ttsReady == false
    val activeStream = voiceState.conversationId?.let { activeStreams[it] }
    val assistantPreview = activeStream?.content?.takeIf { it.isNotBlank() } ?: voiceState.assistantPartial

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "AI 语音助手",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "离线唤醒 · 普通话/四川话离线识别 · 可打断连续对话",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (showSetup) {
            item {
                SetupCard(
                    hasProfile = hasProfile,
                    profileName = profile?.name,
                    asrOp = asrOp,
                    asrFileReady = asrFileReady,
                    asrOutdated = asrOutdated,
                    asrReady = asrReady,
                    serviceRunning = voiceState.serviceRunning,
                    ttsReady = voiceState.ttsReady,
                    ttsError = voiceState.ttsError,
                    onOpenSettings = onOpenSettings,
                    onDownload = { voiceVm.startAsrDownload() },
                    onCancelDownload = { voiceVm.cancelAsrDownload() },
                    onImport = { launchAsrImport() },
                    onTestTts = { voiceVm.testTts() },
                )
            }
        }

        item {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                VoiceOrb(phase = phase, modifier = Modifier.size(184.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    text = voiceState.statusText,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "当前唤醒词：「$activeWord」",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (permissionNotice != null) {
                    Text(
                        text = permissionNotice!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 6.dp, start = 8.dp, end = 8.dp),
                    )
                }
            }
        }

        item {
            WakeToggleCard(
                isOn = isOn,
                pending = pendingEnable,
                voiceState = voiceState,
                onToggle = { checked -> if (checked) requestEnable() else { pendingEnable = false; voiceVm.disableWake() } },
            )
        }

        if (voiceState.serviceRunning && settings?.overlayEnabled != false && !overlayGranted) {
            item {
                com.example.aiassistant.ui.components.SectionCard(title = "顶部浮窗") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("未授予「显示在其他应用上层」权限", fontWeight = FontWeight.SemiBold)
                            Text(
                                "授权后，语音唤醒时会在系统顶部显示浮窗并实时展示对话文字。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { openOverlayPermissionSettings(context) }) { Text("去授权") }
                    }
                }
            }
        }

        if (phase == VoicePhase.LISTENING || phase == VoicePhase.RECOGNIZING || phase == VoicePhase.THINKING ||
            phase == VoicePhase.SPEAKING || phase == VoicePhase.PAUSED
        ) {
            item {
                val label = when (phase) {
                    VoicePhase.LISTENING -> "结束本轮"
                    VoicePhase.RECOGNIZING -> "取消"
                    VoicePhase.THINKING -> "取消"
                    VoicePhase.SPEAKING -> "打断并继续听"
                    VoicePhase.PAUSED -> "恢复语音唤醒"
                    else -> ""
                }
                FilledTonalButton(
                    onClick = { voiceVm.interruptOrResume() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = if (phase == VoicePhase.PAUSED) Icons.Rounded.Mic else Icons.Rounded.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(label)
                }
            }
        }

        if (phase == VoicePhase.LISTENING || phase == VoicePhase.RECOGNIZING || phase == VoicePhase.THINKING ||
            phase == VoicePhase.SPEAKING ||
            (voiceState.conversationId != null && voiceState.lastUserText != null)
        ) {
            item {
                SessionCard(
                    voiceState = voiceState,
                    assistantPreview = assistantPreview,
                    onOpenConversation = onOpenConversation,
                )
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistChip(
                    onClick = { showWakeSheet = true },
                    label = { Text("唤醒词：$activeWord") },
                    leadingIcon = { Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
                AssistChip(
                    onClick = onOpenSettings,
                    label = { Text("语音设置") },
                )
                AssistChip(
                    onClick = { voiceVm.runSelfCheck() },
                    label = { Text("语音自检") },
                )
            }
        }

        item {
            SectionHintCard(
                title = "怎么用",
                lines = listOf(
                    "开启语音唤醒后，锁屏或后台说「$activeWord」即可开始对话；只说唤醒词时会先收到一句语音回应，也可以一口气说「$activeWord，今天几号」直接提问。",
                    "支持普通话和四川话（离线整句识别）：说完后稍等约 0.5–2 秒出结果，界面会显示「正在识别…」，聆听时没有实时字幕。",
                    "语音指令：说「播放周杰伦的歌」「暂停」「下一首」会在设置选定的音乐 App（QQ音乐 / 网易云音乐 / 汽水音乐）中搜索或控制；说「导航去宽窄巷子，途经天府广场和春熙路」会调起高德地图做多途经点路线规划（需在设置填写高德 Web 服务 Key 并安装高德地图）。",
                    "AI 思考或播报时可以直接开口打断并继续追问；如果环境嘈杂或误触发较多，可在设置关闭「全双工语音打断」，改为点下面的按钮或通知栏「打断」。",
                    "其他 App 正在播放音乐等音频时也可以直接唤醒，助手会说/听得更清楚并自动压低媒体音量，会话结束后恢复。",
                    "在设置开启「顶部浮窗」并授予「显示在其他应用上层」权限后，唤醒时会在屏幕顶部显示悬浮窗和对话文字。",
                    "回答播报结束后会自动继续聆听，直接追问即可；沉默超时或说「退出 / 再见」会回到等待唤醒。",
                    "可以在设置里切换助手人设（温柔贴心 / 活泼元气 / 沉稳可靠）并开启共情回复；会根据文字内容粗略判断情绪并微调播报语气，可能不准，可关闭。",
                    "可以直接问天气，例如「$activeWord，现在天气怎么样」「明天会下雨吗」；天气由 AI 模型结合 Open-Meteo 实时数据回答，需要联网。",
                    "查当前位置天气需要允许「精确位置（GPS）」；也可以直接说城市名（如「北京天气」）。",
                    "每次唤醒都会开始新会话，之前的对话不会保存；首次使用需配置 AI 模型并下载约 740MB 的离线识别模型。",
                ),
            )
        }
    }

    if (showWakeSheet) {
        WakeWordSheet(
            voiceVm = voiceVm,
            settings = settings,
            onDismiss = { showWakeSheet = false },
        )
    }

    if (showLocalImportPicker) {
        LocalFilePickerDialog(
            kind = ImportKind.ARCHIVE,
            title = "选择语音识别模型压缩包",
            onPick = { file ->
                showLocalImportPicker = false
                permissionNotice = null
                voiceVm.importAsrModel(Uri.fromFile(file))
            },
            onDismiss = { showLocalImportPicker = false },
        )
    }
}

@Composable
private fun SetupCard(
    hasProfile: Boolean,
    profileName: String?,
    asrOp: AsrOpState,
    asrFileReady: Boolean,
    asrOutdated: Boolean,
    asrReady: Boolean,
    serviceRunning: Boolean,
    ttsReady: Boolean?,
    ttsError: String?,
    onOpenSettings: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onImport: () -> Unit,
    onTestTts: () -> Unit,
) {
    com.example.aiassistant.ui.components.SectionCard(
        title = "开始使用",
        subtitle = "完成下面的准备后，就可以锁屏唤醒语音助手",
    ) {
        // AI 模型
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (hasProfile) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (hasProfile) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("AI 模型", fontWeight = FontWeight.SemiBold)
                Text(
                    if (hasProfile) "已配置：${profileName.orEmpty()}" else "尚未配置；可在设置中手动添加模型，或在 设置 → 配置文件 导入/编辑配置文件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!hasProfile) {
                TextButton(onClick = onOpenSettings) { Text("去配置") }
            }
        }

        // ASR 模型
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (asrFileReady || asrReady) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (asrFileReady || asrReady) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("普通话 + 四川话离线识别模型", fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            asrReady -> "已就绪：本地离线整句识别，支持普通话和四川话"
                            asrFileReady && serviceRunning -> "模型已安装，正在加载到内存…（模型较大，需数秒）"
                            asrFileReady -> "已安装：开启语音唤醒后会自动加载（也可先运行语音自检）"
                            asrOutdated -> "检测到旧版模型（不兼容），请重新下载约 740MB 或从本地导入"
                            else -> "未安装（约 740MB，首次使用需在 Wi-Fi 下下载或从本地导入）"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when (val op = asrOp) {
                is AsrOpState.Downloading -> {
                    val progress = op.progress.coerceIn(0f, 1f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.size(10.dp))
                        Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onCancelDownload) { Text("取消") }
                    }
                }
                is AsrOpState.Importing -> {
                    val progress = op.progress?.coerceIn(0f, 1f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (progress != null) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.size(10.dp))
                            Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                        } else {
                            LinearProgressIndicator(modifier = Modifier.weight(1f))
                            Spacer(Modifier.size(10.dp))
                        }
                        Text("正在导入模型压缩包…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                AsrOpState.Idle -> {
                    if (!asrFileReady) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(onClick = onDownload) { Text("下载模型") }
                            TextButton(onClick = onImport) { Text("从本地导入") }
                        }
                    } else if (serviceRunning && !asrReady) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(8.dp))
                            Text("首次加载模型需要几秒钟…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        if (ttsReady == false) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.size(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("系统语音播报不可用", fontWeight = FontWeight.SemiBold)
                    Text(
                        ttsError ?: "请在系统设置中安装或启用中文文字转语音引擎",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onTestTts) { Text("测试播报") }
            }
        }
    }
}

@Composable
private fun WakeToggleCard(
    isOn: Boolean,
    pending: Boolean,
    voiceState: VoiceUiState,
    onToggle: (Boolean) -> Unit,
) {
    com.example.aiassistant.ui.components.SectionCard(title = "语音唤醒") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        voiceState.phase == VoicePhase.ERROR && voiceState.serviceRunning -> "语音引擎出错"
                        voiceState.serviceRunning -> "已开启"
                        pending -> "正在开启…"
                        else -> "未开启"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when {
                        voiceState.phase == VoicePhase.ERROR && voiceState.serviceRunning ->
                            voiceState.error ?: "请关闭后再重新开启语音唤醒"
                        voiceState.serviceRunning -> "锁屏和后台也能唤醒；通知栏会常驻显示状态与打断/停止按钮"
                        else -> "开启后需要麦克风权限（Android 13+ 还会请求通知权限），并会显示常驻通知"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (voiceState.phase == VoicePhase.ERROR && voiceState.serviceRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.size(12.dp))
            Switch(
                checked = isOn,
                onCheckedChange = onToggle,
                enabled = !pending,
            )
        }
    }
}

@Composable
private fun SessionCard(
    voiceState: VoiceUiState,
    assistantPreview: String?,
    onOpenConversation: () -> Unit,
) {
    com.example.aiassistant.ui.components.SectionCard(title = "本次对话") {
        if (voiceState.phase == VoicePhase.RECOGNIZING) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("正在识别…", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (voiceState.userEmotion != UserEmotion.NEUTRAL) {
            Text(
                text = "听起来${voiceState.userEmotion.label()} · ${voiceState.speechStyle.label}语气",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val userText = voiceState.lastUserText
        if (!userText.isNullOrBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("你说", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(userText, style = MaterialTheme.typography.bodyLarge)
            }
        }
        when (voiceState.phase) {
            VoicePhase.THINKING -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("正在思考…", style = MaterialTheme.typography.bodyMedium)
                }
            }
            VoicePhase.SPEAKING -> {
                if (!assistantPreview.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("助手", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(
                            text = assistantPreview,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 7,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            else -> {
                if (!assistantPreview.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("助手", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(
                            text = assistantPreview,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (voiceState.conversationId != null) {
            TextButton(
                onClick = onOpenConversation,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text("查看完整对话")
            }
        }
    }
}

@Composable
private fun SectionHintCard(title: String, lines: List<String>) {
    com.example.aiassistant.ui.components.SectionCard(title = title) {
        lines.forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("•", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun VoiceOrb(phase: VoicePhase, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val orbColor = when (phase) {
        VoicePhase.IDLE -> scheme.primary
        VoicePhase.LISTENING -> Color(0xFF14866D)
        VoicePhase.RECOGNIZING -> Color(0xFF0E7490)
        VoicePhase.THINKING -> scheme.tertiary
        VoicePhase.SPEAKING -> Color(0xFF3F5BD9)
        VoicePhase.PAUSED -> Color(0xFF8A6D1F)
        VoicePhase.ERROR -> scheme.error
        VoicePhase.STARTING -> scheme.primary
        VoicePhase.OFF -> scheme.outline
    }
    val active = phase == VoicePhase.LISTENING || phase == VoicePhase.RECOGNIZING || phase == VoicePhase.THINKING ||
        phase == VoicePhase.SPEAKING || phase == VoicePhase.STARTING
    val transition = rememberInfiniteTransition(label = "voice-orb")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "voice-orb-pulse",
    )
    val icon: ImageVector = when (phase) {
        VoicePhase.LISTENING -> Icons.Rounded.Mic
        VoicePhase.RECOGNIZING -> Icons.Rounded.GraphicEq
        VoicePhase.THINKING -> Icons.Rounded.AutoAwesome
        VoicePhase.SPEAKING -> Icons.Rounded.VolumeUp
        VoicePhase.PAUSED -> Icons.Rounded.Pause
        VoicePhase.ERROR -> Icons.Rounded.ErrorOutline
        else -> Icons.Rounded.Mic
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension / 2f
            if (active) {
                drawGlow(center, baseRadius * (0.86f + 0.12f * pulse), orbColor.copy(alpha = 0.10f + 0.08f * (1f - pulse)))
            } else {
                drawCircle(color = orbColor.copy(alpha = 0.12f), radius = baseRadius * 0.86f, center = center)
            }
            drawCircle(color = orbColor.copy(alpha = 0.18f), radius = baseRadius * 0.74f, center = center)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(orbColor.copy(alpha = 0.96f), orbColor.copy(alpha = 0.72f)),
                    center = center,
                    radius = baseRadius * 0.62f,
                ),
                radius = baseRadius * 0.62f,
                center = center,
            )
        }
        if (phase == VoicePhase.STARTING) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 3.dp,
                modifier = Modifier.size(48.dp),
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(56.dp),
            )
        }
    }
}

private fun DrawScope.drawGlow(center: Offset, radius: Float, color: Color) {
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color, color.copy(alpha = 0f)),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}
