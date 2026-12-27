package com.example.aiassistant.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.aiassistant.BuildConfig
import com.example.aiassistant.data.config.AppConfigFileCodec
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.ModelProfile
import com.example.aiassistant.domain.model.PromptTemplate
import com.example.aiassistant.domain.model.ThemeMode
import com.example.aiassistant.ui.AsrOpState
import com.example.aiassistant.ui.ProfileTestState
import com.example.aiassistant.ui.SettingsViewModel
import com.example.aiassistant.ui.VoiceViewModel
import com.example.aiassistant.ui.components.LocalFilePickerDialog
import com.example.aiassistant.ui.components.SectionCard
import com.example.aiassistant.ui.components.launchImportPicker
import com.example.aiassistant.ui.components.launchSafely
import com.example.aiassistant.ui.components.openOverlayPermissionSettings
import com.example.aiassistant.ui.components.rememberOverlayPermissionGranted
import com.example.aiassistant.ui.voice.WakeWordSheet
import com.example.aiassistant.util.ApiUrl
import com.example.aiassistant.util.ImportKind
import com.example.aiassistant.device.MusicApp
import com.example.aiassistant.voice.PersonaCatalog
import java.util.UUID

@Composable
fun SettingsScreen(
    settingsVm: SettingsViewModel,
    voiceVm: VoiceViewModel,
) {
    val settings by settingsVm.settings.collectAsStateWithLifecycle()
    val testStates by settingsVm.testStates.collectAsStateWithLifecycle()
    val voiceState by voiceVm.voiceState.collectAsStateWithLifecycle()
    val asrOp by voiceVm.asrOp.collectAsStateWithLifecycle()
    val asrFileReady by voiceVm.asrFileReady.collectAsStateWithLifecycle()
    val asrOutdated by voiceVm.asrOutdated.collectAsStateWithLifecycle()
    val ttsTesting by voiceVm.ttsTesting.collectAsStateWithLifecycle()
    val importConfigPreview by settingsVm.importPreview.collectAsStateWithLifecycle()
    val overlayGranted = rememberOverlayPermissionGranted()
    val context = LocalContext.current
    val current = settings

    var showWakeSheet by remember { mutableStateOf(false) }
    var showModelEditor by remember { mutableStateOf(false) }
    var editorTarget by remember { mutableStateOf<ModelProfile?>(null) }
    var deleteProfileTarget by remember { mutableStateOf<ModelProfile?>(null) }
    var showDefaultPromptEditor by remember { mutableStateOf(false) }
    var showVoicePromptEditor by remember { mutableStateOf(false) }
    var templateEditorTarget by remember { mutableStateOf<PromptTemplate?>(null) }
    var showTemplateEditor by remember { mutableStateOf(false) }
    var deleteTemplateTarget by remember { mutableStateOf<PromptTemplate?>(null) }
    var showDeleteAsrConfirm by remember { mutableStateOf(false) }
    var showAmapKeyEditor by remember { mutableStateOf(false) }
    var localPickerKind by remember { mutableStateOf<ImportKind?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) voiceVm.importAsrModel(uri)
    }
    val importGetContentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) voiceVm.importAsrModel(uri)
    }
    val exportConfigLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) settingsVm.exportConfig(uri)
    }
    val importConfigLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) settingsVm.loadConfigForImport(uri)
    }
    val importConfigGetContentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) settingsVm.loadConfigForImport(uri)
    }

    fun launchConfigImport() {
        launchImportPicker(
            openDocument = importConfigLauncher,
            getContent = importConfigGetContentLauncher,
            mimeTypes = arrayOf("application/json", "text/plain", "*/*"),
        ) {
            settingsVm.showMessage("系统文件选择器不可用，已切换为内置文件选择")
            localPickerKind = ImportKind.CONFIG
        }
    }

    fun launchAsrImport() {
        launchImportPicker(openDocument = importLauncher, getContent = importGetContentLauncher) {
            settingsVm.showMessage("系统文件选择器不可用，已切换为内置文件选择")
            localPickerKind = ImportKind.ARCHIVE
        }
    }

    fun launchConfigExport() {
        if (!exportConfigLauncher.launchSafely("ai-assistant-config.json")) {
            settingsVm.showMessage("系统文件选择器不可用，正在保存到 App 专属文档目录…")
            settingsVm.exportConfigToLocalFile()
        }
    }

    var preciseLocation by remember { mutableStateOf(hasFineLocation(context)) }
    var approxLocation by remember { mutableStateOf(hasCoarseLocation(context)) }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        preciseLocation = hasFineLocation(context)
        approxLocation = hasCoarseLocation(context)
        when {
            preciseLocation -> {
                voiceVm.refreshWakeServiceForLocation()
                settingsVm.showMessage("已允许精确位置（GPS），查询天气时会单次定位")
            }
            approxLocation -> {
                settingsVm.showMessage("只允许了大致位置，GPS 不可用；请在系统设置中选择“精确位置”，或直接说城市名")
            }
            else -> {
                settingsVm.showMessage("未允许定位；可直接说城市名查询天气，例如“北京天气”")
            }
        }
    }

    var batteryIgnoring by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        batteryIgnoring = isIgnoringBatteryOptimizations(context)
        preciseLocation = hasFineLocation(context)
        approxLocation = hasCoarseLocation(context)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Column {
                Text("设置", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    "模型、语音唤醒、提示词与本地数据",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // ---------------- 配置文件 ----------------
        item {
            val profileCount = current?.profiles?.size ?: 0
            SectionCard(
                title = "配置文件",
                subtitle = "把全部大模型配置（多套）与高德 Web 服务 Key 保存为一份可编辑的 JSON 文件，支持导入、导出；不包含聊天记录及其他设置。文件含明文密钥，请勿分享。",
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Button(
                        onClick = { launchConfigExport() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("导出文件", maxLines = 1) }
                    OutlinedButton(
                        onClick = { launchConfigImport() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("导入文件", maxLines = 1) }
                    TextButton(
                        onClick = { localPickerKind = ImportKind.CONFIG },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("内置选择", maxLines = 1) }
                }
                Text(
                    "当前 $profileCount 个模型配置 · 高德 Key ${if (current?.amapWebKey.isNullOrBlank()) "未配置" else "已配置"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "导入会替换现有全部模型配置并设置默认模型；文件未写 amapWebKey 时保留本机高德 Key，写空字符串则清除。导出的文件会明文包含 API Key 与高德 Key。车机无系统文件选择器时请用「内置选择」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // ---------------- AI 模型 ----------------
        item {
            SectionCard(
                title = "AI 模型",
                subtitle = "支持多个 OpenAI 兼容接口；文字聊天可在顶栏切换，语音助手使用默认模型（未单独指定时会话跟随默认）。",
            ) {
                val profiles = current?.profiles.orEmpty()
                if (profiles.isEmpty()) {
                    Text(
                        "还没有模型配置。添加后即可开始聊天和语音对话。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                profiles.forEachIndexed { index, profile ->
                    val isDefault = profile.id == current?.defaultProfileId
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        profile.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isDefault) Pill("默认", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                                    if (profile.supportsVision) Pill("视觉", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                                }
                                Text(
                                    "${profile.modelId} · ${ApiUrl.normalizeBase(profile.baseUrl) ?: profile.baseUrl}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = {
                                editorTarget = profile
                                showModelEditor = true
                            }) {
                                Icon(Icons.Rounded.Edit, contentDescription = "编辑模型")
                            }
                            IconButton(onClick = { deleteProfileTarget = profile }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除模型")
                            }
                        }
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (!isDefault) {
                                TextButton(onClick = { settingsVm.setDefaultProfile(profile.id) }) { Text("设为默认") }
                            }
                            TextButton(
                                onClick = { settingsVm.testProfile(profile) },
                                enabled = testStates[profile.id] != ProfileTestState.Testing,
                            ) {
                                if (testStates[profile.id] == ProfileTestState.Testing) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text("测试连接")
                            }
                        }
                        when (val ts = testStates[profile.id]) {
                            is ProfileTestState.Done -> {
                                val r = ts.result
                                Text(
                                    text = if (r.success) "✓ ${r.message}${r.latencyMs?.let { "（${it}ms）" } ?: ""}" else "✗ ${r.message}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (r.success) androidx.compose.ui.graphics.Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                                )
                            }
                            else -> Unit
                        }
                        if (index != profiles.lastIndex) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        editorTarget = null
                        showModelEditor = true
                    },
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("添加模型")
                }
            }
        }

        // ---------------- 天气与位置 ----------------
        item {
            SectionCard(
                title = "天气与位置",
                subtitle = "天气由 AI 模型结合 Open-Meteo 实时数据回答；需要配置模型并联网，不依赖单独的天气 Key。",
            ) {
                Text("GPS 精确定位权限", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                val status = when {
                    preciseLocation -> "已允许精确位置（GPS）"
                    approxLocation -> "仅允许大致位置，无法使用 GPS 定位"
                    else -> "未允许定位"
                }
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        preciseLocation -> androidx.compose.ui.graphics.Color(0xFF2E7D32)
                        approxLocation -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!preciseLocation) {
                        Button(
                            onClick = {
                                locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                    ),
                                )
                            },
                        ) {
                            Text(if (approxLocation) "开启精确位置" else "允许 GPS 定位")
                        }
                    }
                    TextButton(onClick = { openAppSettings(context) }) { Text("系统设置") }
                }
                if (approxLocation && !preciseLocation) {
                    Text(
                        "系统只授予了大致位置。请到“系统设置 → 应用 → AI 语音助手 → 权限 → 位置信息”选择“精确位置”；或者查询天气时直接说城市名。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "仅在查询天气时获取一次 GPS 定位，不持续追踪；坐标不保存、不发给大模型，只用于向 Open-Meteo 查询天气。没有 GPS 权限/定位超时，或室内定位不到时，大模型会引导开启精确位置或直接说城市名（如“北京天气”）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "天气数据来源：Open-Meteo.com（CC BY 4.0），按 GPS 坐标匹配最近模型网格，可能与局地实况存在差异，仅供参考；实时天气需要手机联网。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // ---------------- 语音助手 ----------------
        item {
            val activeWord = current?.activeWakeWord()?.text ?: "你好小助手"
            SectionCard(
                title = "语音助手",
                subtitle = "离线唤醒与离线方言识别（普通话 + 四川话）；AI 回答通过默认模型联网生成，系统 TTS 负责播报。",
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("唤醒词", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "当前：「$activeWord」 · 可在 App 内输入 2–6 个汉字自由更换",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { showWakeSheet = true }) { Text("管理唤醒词") }
                }

                HorizontalDivider()

                Text("连续聆听等待时间", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "回答播报结束后，在这个时间内直接说话即可继续追问，无需再说唤醒词；超时后回到待唤醒。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(5, 10, 15, 20, 30).forEach { sec ->
                        FilterChip(
                            selected = (current?.followUpTimeoutSec ?: 10) == sec,
                            onClick = { settingsVm.setFollowUpTimeout(sec) },
                            label = { Text("$sec 秒") },
                        )
                    }
                }

                HorizontalDivider()

                val fullDuplexOn = current?.fullDuplexEnabled ?: true
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("全双工语音打断", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            when {
                                voiceState.aecAvailable == false ->
                                    "本机未检测到可用的硬件回声消除（AEC），将自动使用半双工：请在通知栏或界面点按打断。"
                                fullDuplexOn ->
                                    "AI 思考或播报时可以直接开口打断并继续提问，无需按键（依赖手机硬件 AEC；环境嘈杂误触发较多时可关闭）。"
                                else ->
                                    "已关闭：AI 播报时请在通知栏或界面点「打断」；关闭后更省电、不易被环境噪声误触发。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = fullDuplexOn,
                        onCheckedChange = { settingsVm.setFullDuplexEnabled(it) },
                    )
                }

                HorizontalDivider()

                val overlayOn = current?.overlayEnabled != false
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("顶部浮窗", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (overlayOn) {
                                "语音唤醒后在屏幕顶部显示悬浮窗，实时展示「你说 / 助手」对话文字（需允许「显示在其他应用上层」）"
                            } else {
                                "已关闭：语音唤醒时不在系统顶部显示浮窗"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = overlayOn,
                        onCheckedChange = { settingsVm.setOverlayEnabled(it) },
                    )
                }
                if (overlayOn) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (overlayGranted) "已授权「显示在其他应用上层」" else "未授权「显示在其他应用上层」，浮窗不会显示",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (overlayGranted) androidx.compose.ui.graphics.Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        if (!overlayGranted) {
                            TextButton(onClick = { openOverlayPermissionSettings(context) }) { Text("去系统授权") }
                        }
                    }
                }

                HorizontalDivider()

                var rate by remember(current?.ttsRate) { mutableFloatStateOf(current?.ttsRate ?: 1.0f) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("播报语速", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            String.format(java.util.Locale.US, "当前 %.1fx", rate),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = { voiceVm.testTts() },
                        enabled = !ttsTesting,
                    ) {
                        if (ttsTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        } else {
                            Icon(Icons.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                        }
                        Text("测试播报")
                    }
                }
                Slider(
                    value = rate,
                    onValueChange = { rate = it },
                    valueRange = 0.8f..1.3f,
                    steps = 4,
                    onValueChangeFinished = { settingsVm.setTtsRate(rate) },
                )

                HorizontalDivider()

                Text("人设与情感", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "选择助手的人设；开启共情后，会根据你说话的文字内容粗略判断情绪，生共情回复，并用系统 TTS 的语速/音高变化带出一点语气。不分析声音，判断可能不准，可随时关闭。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val selectedPersona = PersonaCatalog.byId(current?.personaId)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PersonaCatalog.presets.forEach { persona ->
                        FilterChip(
                            selected = selectedPersona.id == persona.id,
                            onClick = { settingsVm.setPersonaId(persona.id) },
                            label = { Text(persona.name) },
                        )
                    }
                }
                Text(
                    "${selectedPersona.description} · 口头禅示例：${selectedPersona.catchphrases.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("共情与情绪识别", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (current?.emotionEnabled != false) {
                                "已开启：回复会先照顾情绪，播报语气随情绪微调"
                            } else {
                                "已关闭：仅保留人设与固定语速，不做情绪判断"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = current?.emotionEnabled != false,
                        onCheckedChange = { settingsVm.setEmotionEnabled(it) },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("唤醒应答", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (current?.wakeReplyEnabled != false) {
                                "只说唤醒词时会先回应一句（随当前人设）；一口气说「唤醒词 + 问题」时直接回答"
                            } else {
                                "已关闭：唤醒后只播放提示音并开始聆听"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = current?.wakeReplyEnabled != false,
                        onCheckedChange = { settingsVm.setWakeReplyEnabled(it) },
                    )
                }

                HorizontalDivider()

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("语音回答风格", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            current?.voiceSystemPrompt.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = { showVoicePromptEditor = true }) { Text("编辑") }
                }

                HorizontalDivider()

                Text(
                    "普通话 + 四川话离线识别模型",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                val asrStatus = when {
                    voiceState.asrModelReady -> "已加载：本地离线整句识别，支持普通话和四川话"
                    asrFileReady -> "模型已安装，正在加载到内存…（模型较大，首次加载需要数秒）"
                    asrOutdated -> "检测到旧版识别模型（不兼容），请重新下载约 740MB 或从本地导入新模型"
                    else -> "未安装（约 740MB，首次使用需下载或从本地导入压缩包）"
                }
                Text(
                    asrStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when (val op = asrOp) {
                    is AsrOpState.Downloading -> {
                        val p = op.progress.coerceIn(0f, 1f)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LinearProgressIndicator(progress = { p }, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(8.dp))
                            Text("${(p * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { voiceVm.cancelAsrDownload() }) { Text("取消") }
                        }
                    }
                    is AsrOpState.Importing -> {
                        val p = op.progress?.coerceIn(0f, 1f)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (p != null) {
                                LinearProgressIndicator(progress = { p }, modifier = Modifier.weight(1f))
                                Text("${(p * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                            } else {
                                LinearProgressIndicator(modifier = Modifier.weight(1f))
                            }
                            Text("正在导入模型压缩包…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    AsrOpState.Idle -> Unit
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (asrOp == AsrOpState.Idle) {
                        if (!asrFileReady) {
                            Button(onClick = { voiceVm.startAsrDownload() }) { Text("下载模型") }
                        } else {
                            TextButton(onClick = { voiceVm.startAsrDownload() }) { Text("重新下载") }
                        }
                        TextButton(onClick = { launchAsrImport() }) { Text("从本地导入") }
                        TextButton(onClick = { localPickerKind = ImportKind.ARCHIVE }) { Text("内置选择") }
                        if (asrFileReady || asrOutdated) {
                            TextButton(onClick = { showDeleteAsrConfirm = true }) {
                                Text("删除模型", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                Text(
                    "模型为 FireRedASR2 CTC int8（下载包约 520MB、安装后约 740MB），离线整句识别普通话与四川话；说完后需要约 0.5–2 秒识别时间，加载较慢且占用内存较多。建议在 Wi-Fi 下下载并预留 1.5GB 以上存储空间。下载地址为 sherpa-onnx 官方 GitHub Release；若无法访问，可在电脑下载 sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2 后拷到手机，用「从本地导入」。模型更新会在当前语音会话结束后生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                HorizontalDivider()

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("语音自检", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "用内置样例音频（含四川话样例）检查唤醒词引擎、普通话/四川话识别模型与系统播报；请先关闭语音唤醒再运行，模型加载可能需要数秒。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = { voiceVm.runSelfCheck() }) { Text("运行自检") }
                }

                HorizontalDivider()

                Text("后台运行与电池优化", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    if (batteryIgnoring) "已加入电池优化白名单。" else "尚未加入电池优化白名单；部分手机会在锁屏后限制后台麦克风。",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (batteryIgnoring) androidx.compose.ui.graphics.Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                )
                Text(
                    "小米/红米：设置 → 应用设置 → 应用管理 → AI 语音助手 → 自启动/省电策略（无限制）；华为/荣耀：应用启动管理 → 手动管理（允许自启动、关联启动、后台活动）；OPPO/vivo/一加：允许自启动与后台高耗电。手机重启后需先打开一次本 App，语音唤醒才会恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { openBatterySettings(context) }) {
                    Text("打开电池优化设置")
                }
            }
        }

        // ---------------- 音乐与导航 ----------------
        item {
            SectionCard(
                title = "音乐与导航",
                subtitle = "仅语音助手生效：说「播放周杰伦的歌」「暂停」「下一首」或「导航去宽窄巷子，途经天府广场和春熙路」。",
            ) {
                Text("音乐 App", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "点歌会通过所选 App 的深链打开搜索页（暂停/继续/上一首/下一首/停止用系统媒体按键控制）；深链是否直达取决于 App 版本，失败时会打开 App 主界面。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val selectedMusic = current?.musicAppId ?: MusicApp.AUTO_ID
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = selectedMusic == MusicApp.AUTO_ID,
                        onClick = { settingsVm.setMusicAppId(MusicApp.AUTO_ID) },
                        label = { Text("自动") },
                    )
                    MusicApp.entries.forEach { app ->
                        FilterChip(
                            selected = selectedMusic == app.id,
                            onClick = { settingsVm.setMusicAppId(app.id) },
                            label = { Text(app.displayName) },
                        )
                    }
                }
                Text(
                    "自动：按 QQ音乐 → 网易云音乐 → 汽水音乐 的顺序选择第一个已安装的 App。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                HorizontalDivider()

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("高德导航（多途经点）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (current?.amapWebKey.isNullOrBlank()) {
                                "未配置高德 Web 服务 Key：请到 lbs.amap.com 创建应用并添加「Web 服务」Key 后填写"
                            } else {
                                "已配置高德 Web 服务 Key：地点解析后调起高德地图 App 做多途经点路线规划/导航"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { showAmapKeyEditor = true }) { Text("设置 Key") }
                }
                Text(
                    "Key 使用 Android Keystore 加密保存在本机；地点名会发送到高德 Web 服务解析为坐标，随后调起高德地图 App（需已安装高德地图）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // ---------------- 提示词 ----------------
        item {
            SectionCard(
                title = "提示词",
                subtitle = "全局系统提示词对所有文字会话生效；语音会话会在此基础上追加「语音回答风格」。",
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("全局系统提示词", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            current?.defaultSystemPrompt?.takeIf { it.isNotBlank() } ?: "（未设置）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = { showDefaultPromptEditor = true }) { Text("编辑") }
                }

                HorizontalDivider()

                Text("提示词模板", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                val templates = current?.templates.orEmpty()
                if (templates.isEmpty()) {
                    Text(
                        "还没有模板。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                templates.forEachIndexed { index, template ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(template.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                template.content.trim(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = {
                            templateEditorTarget = template
                            showTemplateEditor = true
                        }) {
                            Icon(Icons.Rounded.Edit, contentDescription = "编辑模板")
                        }
                        IconButton(onClick = { deleteTemplateTarget = template }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除模板")
                        }
                    }
                    if (index != templates.lastIndex) HorizontalDivider()
                }
                OutlinedButton(onClick = {
                    templateEditorTarget = null
                    showTemplateEditor = true
                }) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("添加模板")
                }
            }
        }

        // ---------------- 外观 ----------------
        item {
            SectionCard(title = "外观") {
                val mode = current?.themeMode ?: ThemeMode.SYSTEM
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == ThemeMode.SYSTEM,
                        onClick = { settingsVm.setThemeMode(ThemeMode.SYSTEM) },
                        label = { Text("跟随系统") },
                    )
                    FilterChip(
                        selected = mode == ThemeMode.LIGHT,
                        onClick = { settingsVm.setThemeMode(ThemeMode.LIGHT) },
                        label = { Text("浅色") },
                    )
                    FilterChip(
                        selected = mode == ThemeMode.DARK,
                        onClick = { settingsVm.setThemeMode(ThemeMode.DARK) },
                        label = { Text("深色") },
                    )
                }
            }
        }

        // ---------------- 数据与关于 ----------------
        item {
            SectionCard(
                title = "数据与关于",
                subtitle = "不记录会话历史：对话只存在于内存中，不写入本地数据库；设置、模型配置与 API Key 保存在本机。",
            ) {
                Text(
                    "每次语音唤醒或点“新对话”都会清空并重建当前会话，App 重启/进程结束后聊天内容为空。需要保留内容时，请在“对话”页右上角菜单导出当前会话 Markdown（由你选择保存位置）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                Text(
                    "版本 ${BuildConfig.VERSION_NAME} · 仅支持 64 位 ARM 安卓设备（Android 8.0+）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "语音能力基于 sherpa-onnx（Apache-2.0）、Zipformer KWS 唤醒模型、FireRedASR2 CTC 识别模型（普通话/四川话）与 Silero VAD；拼音转换使用 pinyin4j（BSD）；Markdown 渲染使用 Markwon（Apache-2.0）。唤醒词与语音识别在本机离线运行；通话、通知与 AI 回答需要网络和用户自备的 API Key。人设、共情与情绪韵律由提示词和系统 TTS 语速/音高实现。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "本应用为自用/测试版本：常驻麦克风监听会有一定耗电，并显示系统麦克风指示与常驻通知。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showWakeSheet) {
        WakeWordSheet(
            voiceVm = voiceVm,
            settings = current,
            onDismiss = { showWakeSheet = false },
        )
    }

    if (showModelEditor) {
        val target = editorTarget
        ModelEditorDialog(
            initial = target,
            isDefault = target != null && target.id == current?.defaultProfileId,
            settingsVm = settingsVm,
            onDismiss = { showModelEditor = false },
        )
    }

    deleteProfileTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteProfileTarget = null },
            title = { Text("删除模型配置") },
            text = { Text("将删除「${target.name}」的配置和加密保存的 API Key；历史对话仍会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    settingsVm.deleteProfile(target.id)
                    deleteProfileTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteProfileTarget = null }) { Text("取消") } },
        )
    }

    if (showDefaultPromptEditor) {
        LongTextEditDialog(
            title = "全局系统提示词",
            initial = current?.defaultSystemPrompt.orEmpty(),
            label = "系统提示词",
            hint = "留空表示不设置全局系统提示词。所有文字会话都会发送这段内容。",
            onSave = { settingsVm.setDefaultSystemPrompt(it); showDefaultPromptEditor = false },
            onDismiss = { showDefaultPromptEditor = false },
        )
    }

    if (showVoicePromptEditor) {
        LongTextEditDialog(
            title = "语音回答风格",
            initial = current?.voiceSystemPrompt.orEmpty(),
            label = "语音回答风格提示词",
            hint = "会追加在全局系统提示词之后，仅对语音会话生效。建议保持「口语化、简短、不用 Markdown」的要求。留空会使用内置默认。",
            onSave = { settingsVm.setVoiceSystemPrompt(it); showVoicePromptEditor = false },
            onDismiss = { showVoicePromptEditor = false },
        )
    }

    if (showTemplateEditor) {
        TemplateEditDialog(
            initial = templateEditorTarget,
            onSave = { template ->
                settingsVm.saveTemplate(template)
                showTemplateEditor = false
            },
            onDismiss = { showTemplateEditor = false },
        )
    }

    deleteTemplateTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTemplateTarget = null },
            title = { Text("删除提示词模板") },
            text = { Text("将删除模板「${target.name}」。") },
            confirmButton = {
                TextButton(onClick = {
                    settingsVm.deleteTemplate(target.id)
                    deleteTemplateTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTemplateTarget = null }) { Text("取消") } },
        )
    }

    if (showAmapKeyEditor) {
        var key by remember { mutableStateOf(current?.amapWebKey.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showAmapKeyEditor = false },
            title = { Text("高德 Web 服务 Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it.trim() },
                        label = { Text("Key（留空表示清除）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "在 lbs.amap.com 控制台创建应用，添加 Key 时服务平台选择「Web 服务」。用于把目的地与途经点解析为坐标后调起高德地图 App。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    settingsVm.setAmapWebKey(key)
                    showAmapKeyEditor = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showAmapKeyEditor = false }) { Text("取消") } },
        )
    }

    if (showDeleteAsrConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAsrConfirm = false },
            title = { Text("删除语音识别模型") },
            text = { Text("删除后语音对话将不可用，直到重新下载或导入模型（约 740MB）。离线唤醒词模型不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteAsrConfirm = false
                    voiceVm.deleteAsrModel()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { showDeleteAsrConfirm = false }) { Text("取消") } },
        )
    }

    localPickerKind?.let { kind ->
        LocalFilePickerDialog(
            kind = kind,
            title = if (kind == ImportKind.CONFIG) "选择配置文件" else "选择语音识别模型压缩包",
            onPick = { file ->
                localPickerKind = null
                val uri = Uri.fromFile(file)
                if (kind == ImportKind.CONFIG) {
                    settingsVm.loadConfigForImport(uri)
                } else {
                    voiceVm.importAsrModel(uri)
                }
            },
            onDismiss = { localPickerKind = null },
        )
    }

    importConfigPreview?.let { config ->
        AlertDialog(
            onDismissRequest = { settingsVm.dismissImportPreview() },
            title = { Text("确认导入配置") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "将导入 ${config.models.size} 个模型配置，并替换当前 ${current?.profiles?.size ?: 0} 个模型配置；其他设置保持不变。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    config.models.forEachIndexed { index, model ->
                        val isDefault = index == config.defaultModelIndex
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    model.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isDefault) Pill("默认", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
                                if (model.supportsVision) Pill("视觉", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                            }
                            Text(
                                "模型名：${model.modelId}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Base URL：${model.baseUrl}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "API Key：${AppConfigFileCodec.maskSecret(model.apiKey)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (index != config.models.lastIndex) HorizontalDivider()
                    }
                    HorizontalDivider()
                    val amapStatus = when (val key = config.amapWebKey) {
                        null -> "保持不变"
                        "" -> "清除本机高德 Key"
                        else -> "更新为 ${AppConfigFileCodec.maskSecret(key)}"
                    }
                    Text("高德 Web 服务 Key：$amapStatus", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "导入后默认模型为「${config.defaultModel.name}」。文件中包含明文密钥，请确认来源可信。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { settingsVm.confirmImportConfig(config) }) { Text("替换并导入") }
            },
            dismissButton = {
                TextButton(onClick = { settingsVm.dismissImportPreview() }) { Text("取消") }
            },
        )
    }

}

@Composable
private fun Pill(text: String, background: androidx.compose.ui.graphics.Color, foreground: androidx.compose.ui.graphics.Color) {
    Surface(shape = RoundedCornerShape(6.dp), color = background) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = foreground,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun LongTextEditDialog(
    title: String,
    initial: String,
    label: String,
    hint: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(label) },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text.trim()) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun TemplateEditDialog(
    initial: PromptTemplate?,
    onSave: (PromptTemplate) -> Unit,
    onDismiss: () -> Unit,
) {
    val id = remember { initial?.id ?: UUID.randomUUID().toString() }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var content by remember { mutableStateOf(initial?.content.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加提示词模板" else "编辑提示词模板") },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 30) name = it },
                    singleLine = true,
                    label = { Text("模板名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("模板内容") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(PromptTemplate(id, name.trim(), content.trim())) },
                enabled = name.isNotBlank() && content.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun hasFineLocation(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun hasCoarseLocation(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun openAppSettings(context: Context) {
    val intents = listOf(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in intents) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
            // 尝试下一个
        }
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    return try {
        val pm = context.getSystemService(PowerManager::class.java)
        pm.isIgnoringBatteryOptimizations(context.packageName)
    } catch (_: Exception) {
        false
    }
}

private fun openBatterySettings(context: Context) {
    val intents = listOf(
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in intents) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
            // 尝试下一个
        }
    }
}
