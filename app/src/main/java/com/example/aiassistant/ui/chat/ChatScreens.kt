package com.example.aiassistant.ui.chat

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.aiassistant.domain.model.Attachment
import com.example.aiassistant.domain.model.ChatMessage
import com.example.aiassistant.domain.model.ChatRole
import com.example.aiassistant.domain.model.MessageStatus
import com.example.aiassistant.domain.model.PromptTemplate
import com.example.aiassistant.ui.ChatViewModel
import com.example.aiassistant.ui.SettingsViewModel
import com.example.aiassistant.ui.components.MarkdownText
import com.example.aiassistant.util.TimeFormat
import java.io.File

private val WEATHER_SUGGESTIONS = listOf("现在天气怎么样", "明天会下雨吗", "北京明天天气怎么样")

/** 对话页：只显示唯一当前会话（纯内存；重启为空；唤醒/新对话会替换）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    chatVm: ChatViewModel,
    settingsVm: SettingsViewModel,
    onOpenSettings: () -> Unit,
) {
    val settings by settingsVm.settings.collectAsStateWithLifecycle()
    val session by chatVm.session.collectAsStateWithLifecycle()
    val messages by chatVm.messages.collectAsStateWithLifecycle()
    val activeStream by chatVm.activeStream.collectAsStateWithLifecycle()
    val isStreaming by chatVm.isStreaming.collectAsStateWithLifecycle()
    val draftAttachments by chatVm.draftAttachments.collectAsStateWithLifecycle()
    val sessionId = session?.id

    val appSettings = settings
    val profile = appSettings?.effectiveProfile(session?.profileId)
    val profiles = appSettings?.profiles.orEmpty()
    val templates = appSettings?.templates.orEmpty()

    var input by rememberSaveable(sessionId) { mutableStateOf("") }
    var showModelMenu by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }
    var showPromptDialog by remember { mutableStateOf(false) }
    var showNewChatConfirm by remember { mutableStateOf(false) }
    var showTemplateSheet by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(ChatViewModel.MAX_IMAGES),
    ) { uris -> chatVm.addImages(uris) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri -> if (uri != null) chatVm.exportMarkdown(uri) }

    val listState = rememberLazyListState()

    val hasStreamingItem = activeStream != null
    val hasRetryRow = !hasStreamingItem && messages.isNotEmpty() && messages.last().role == ChatRole.USER
    val totalItems = messages.size + (if (hasStreamingItem) 1 else 0) + (if (hasRetryRow) 1 else 0)

    LaunchedEffect(messages.size, hasStreamingItem, hasRetryRow) {
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }
    val streamingLength = activeStream?.content?.length ?: 0
    LaunchedEffect(streamingLength) {
        if (hasStreamingItem && totalItems > 0) {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            if (lastVisible >= totalItems - 3) {
                listState.scrollToItem(totalItems - 1)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        session?.title ?: "新对话",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = profile?.let { "${it.name} · ${it.modelId}" } ?: "尚未配置模型",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (profile == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
            },
            actions = {
                Box {
                    TextButton(onClick = { showModelMenu = true }) {
                        Text(
                            text = profile?.name?.take(10) ?: "选择模型",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DropdownMenu(expanded = showModelMenu, onDismissRequest = { showModelMenu = false }) {
                        if (profiles.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text("尚未配置模型，去设置添加") },
                                onClick = {
                                    showModelMenu = false
                                    onOpenSettings()
                                },
                            )
                        } else {
                            profiles.forEach { p ->
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(p.name)
                                            Text(
                                                p.modelId,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    leadingIcon = {
                                        if (p.id == profile?.id) {
                                            Icon(Icons.Rounded.Check, contentDescription = "当前模型")
                                        }
                                    },
                                    onClick = {
                                        showModelMenu = false
                                        chatVm.setProfile(p.id)
                                    },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("管理模型配置") },
                                onClick = {
                                    showModelMenu = false
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                }
                Box {
                    IconButton(onClick = { showOverflow = true }) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "更多")
                    }
                    DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                        DropdownMenuItem(
                            text = { Text("本会话系统提示词") },
                            onClick = { showOverflow = false; showPromptDialog = true },
                        )
                        DropdownMenuItem(
                            text = { Text("导出当前会话 Markdown") },
                            enabled = messages.isNotEmpty(),
                            onClick = {
                                showOverflow = false
                                val launched = runCatching {
                                    exportLauncher.launch("ai-chat-${TimeFormat.fileStamp()}.md")
                                }.isSuccess
                                if (!launched) {
                                    chatVm.showMessage("系统文件选择器不可用，正在保存到 App 文档目录…")
                                    chatVm.exportMarkdownToLocalFile()
                                }
                            },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("新对话（清空当前会话）") },
                            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                            onClick = {
                                showOverflow = false
                                if (messages.isNotEmpty() || activeStream != null) {
                                    showNewChatConfirm = true
                                } else {
                                    chatVm.newConversation()
                                }
                            },
                        )
                    }
                }
            },
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty() && activeStream == null) {
                EmptyChatState(
                    hasProfile = profile != null,
                    onQuickAsk = { prompt -> chatVm.send(prompt) },
                    onOpenSettings = onOpenSettings,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(messages, key = { _, m -> m.id }) { index, message ->
                        val isLastAssistant = index == messages.lastIndex && message.role == ChatRole.ASSISTANT
                        MessageBubble(
                            message = message,
                            isLastAssistant = isLastAssistant && !isStreaming,
                            onRegenerate = { chatVm.regenerate() },
                        )
                    }
                    if (hasStreamingItem) {
                        item(key = "streaming") {
                            StreamingBubble(
                                content = activeStream?.content.orEmpty(),
                                reasoning = activeStream?.reasoning.orEmpty(),
                            )
                        }
                    }
                    if (hasRetryRow) {
                        item(key = "retry-row") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = { chatVm.regenerate() }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("重新生成回复")
                                }
                            }
                        }
                    }
                }
            }
        }

        InputBar(
            input = input,
            onInputChange = { input = it },
            drafts = draftAttachments,
            supportsVision = profile?.supportsVision == true,
            hasProfile = profile != null,
            isStreaming = isStreaming,
            onPickImages = {
                val launched = runCatching {
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }.isSuccess
                if (!launched) chatVm.showMessage("当前系统没有可用的图片选择器")
            },
            onRemoveDraft = { chatVm.removeDraftAttachment(it) },
            onTemplate = { showTemplateSheet = true },
            onSend = {
                val text = input
                if (chatVm.send(text)) input = ""
            },
            onStop = { chatVm.stop() },
            onOpenSettings = onOpenSettings,
        )
    }

    if (showPromptDialog) {
        var prompt by remember(sessionId) { mutableStateOf(session?.systemPrompt.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showPromptDialog = false },
            title = { Text("本会话系统提示词") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        minLines = 4,
                        maxLines = 8,
                        label = { Text("留空则使用全局默认") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "当前全局默认：" + (settings?.defaultSystemPrompt?.takeIf { it.isNotBlank() } ?: "（未设置）"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    chatVm.setSystemPrompt(prompt)
                    showPromptDialog = false
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showPromptDialog = false }) { Text("取消") } },
        )
    }

    if (showNewChatConfirm) {
        AlertDialog(
            onDismissRequest = { showNewChatConfirm = false },
            title = { Text("开始新对话？") },
            text = { Text("将清空当前对话的全部消息；本应用不保存历史，清空后无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    showNewChatConfirm = false
                    chatVm.newConversation()
                }) { Text("清空并开始") }
            },
            dismissButton = { TextButton(onClick = { showNewChatConfirm = false }) { Text("取消") } },
        )
    }

    if (showTemplateSheet) {
        TemplatePickerSheet(
            templates = templates,
            onPick = { template ->
                input = if (input.isBlank()) template.content else input.trimEnd() + "\n" + template.content
                showTemplateSheet = false
            },
            onManage = {
                showTemplateSheet = false
                onOpenSettings()
            },
            onDismiss = { showTemplateSheet = false },
        )
    }
}

@Composable
private fun EmptyChatState(
    hasProfile: Boolean,
    onQuickAsk: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Rounded.Description,
            contentDescription = null,
            modifier = Modifier.size(52.dp),
            tint = MaterialTheme.colorScheme.outline,
        )
        Spacer(Modifier.height(10.dp))
        Text("有什么可以帮你？", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "对话只保留在当前运行中，不保存历史；每次语音唤醒或点「新对话」都会开始新会话。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Text("试试问天气（实时数据交给大模型回答）：", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WEATHER_SUGGESTIONS.forEach { prompt ->
                AssistChip(
                    onClick = { onQuickAsk(prompt) },
                    label = { Text(prompt) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (hasProfile) {
                "当前位置天气需要允许「精确位置（GPS）」并在室外/窗边获得定位；也可以直接说城市名，如「北京天气」。天气数据来自 Open-Meteo，仅供参考。"
            } else {
                "聊天和天气问答都需要先配置 AI 模型；天气还需要联网，并允许 GPS 定位或直接说城市名。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (!hasProfile) {
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = onOpenSettings) { Text("去配置模型") }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    isLastAssistant: Boolean,
    onRegenerate: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val isUser = message.role == ChatRole.USER

    if (isUser) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(0.86f),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (message.attachments.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            message.attachments.forEach { attachment ->
                                AsyncImage(
                                    model = attachmentFile(context, attachment.path),
                                    contentDescription = "图片",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(110.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                )
                            }
                        }
                    }
                    if (message.content.isNotBlank()) {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Text(
                        text = TimeFormat.relative(message.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f),
                        modifier = Modifier.align(Alignment.End),
                    )
                }
            }
        }
        return
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(0.94f),
        ) {
            Column(
                modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!message.reasoning.isNullOrBlank()) {
                    var expanded by remember { mutableStateOf(false) }
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                    ) {
                        Text(if (expanded) "收起思考过程" else "查看思考过程", style = MaterialTheme.typography.labelMedium)
                    }
                    if (expanded) {
                        Text(
                            text = message.reasoning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
                if (message.content.isNotBlank()) {
                    MarkdownText(
                        markdown = message.content,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (message.status == MessageStatus.ERROR) {
                    Text(
                        text = message.error ?: "生成失败",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (isLastAssistant) {
                        TextButton(
                            onClick = onRegenerate,
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("重试")
                        }
                    }
                }
                if (message.status == MessageStatus.STOPPED) {
                    Text(
                        text = "已停止生成",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        if (!message.modelLabel.isNullOrBlank()) {
                            Text(
                                text = message.modelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = TimeFormat.relative(message.createdAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (message.content.isNotBlank()) {
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(message.content))
                                Toast.makeText(context, "已复制回复", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = "复制回复",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (isLastAssistant && message.status != MessageStatus.ERROR) {
                        IconButton(
                            onClick = onRegenerate,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = "重新生成",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingBubble(content: String, reasoning: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 4.dp, bottomEnd = 18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(0.94f),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (reasoning.isNotBlank() && content.isBlank()) {
                    Text(
                        text = reasoning.takeLast(500),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (content.isNotBlank()) {
                    MarkdownText(markdown = content, modifier = Modifier.fillMaxWidth())
                }
                if (content.isBlank() && reasoning.isBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("正在思考…", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                        Text("正在生成…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun InputBar(
    input: String,
    onInputChange: (String) -> Unit,
    drafts: List<Attachment>,
    supportsVision: Boolean,
    hasProfile: Boolean,
    isStreaming: Boolean,
    onPickImages: () -> Unit,
    onRemoveDraft: (Attachment) -> Unit,
    onTemplate: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (drafts.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    drafts.forEach { attachment ->
                        Box {
                            AsyncImage(
                                model = attachmentFile(context, attachment.path),
                                contentDescription = "待发送图片",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(76.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                            Surface(
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.6f),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .clickable { onRemoveDraft(attachment) },
                            ) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "移除图片",
                                    tint = Color.White,
                                    modifier = Modifier.padding(3.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (!hasProfile) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 6.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "尚未配置 AI 模型，配置后即可聊天和查询天气",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onOpenSettings) { Text("去配置") }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                IconButton(onClick = onTemplate) {
                    Icon(Icons.Rounded.Description, contentDescription = "提示词模板")
                }
                if (supportsVision) {
                    IconButton(onClick = onPickImages) {
                        Icon(Icons.Rounded.Image, contentDescription = "添加图片")
                    }
                }
                TextField(
                    value = input,
                    onValueChange = onInputChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(if (hasProfile) "输入消息…（可问天气）" else "请先配置模型") },
                    maxLines = 5,
                    shape = RoundedCornerShape(22.dp),
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    ),
                )
                Spacer(Modifier.width(6.dp))
                FilledIconButton(
                    onClick = { if (isStreaming) onStop() else onSend() },
                    enabled = isStreaming || (hasProfile && (input.isNotBlank() || drafts.isNotEmpty())),
                ) {
                    Icon(
                        imageVector = if (isStreaming) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.Send,
                        contentDescription = if (isStreaming) "停止生成" else "发送",
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TemplatePickerSheet(
    templates: List<PromptTemplate>,
    onPick: (PromptTemplate) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("提示词模板", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "点击模板会填入输入框，你可以继续补充内容再发送。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (templates.isEmpty()) {
                Text(
                    "还没有模板，可以在设置中添加。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
            templates.forEach { template ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onPick(template) },
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(template.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            template.content.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            TextButton(onClick = onManage, modifier = Modifier.align(Alignment.End)) {
                Text("管理提示词模板")
            }
        }
    }
}

private fun attachmentFile(context: Context, path: String): File =
    File(File(context.filesDir, "attachments"), path)
