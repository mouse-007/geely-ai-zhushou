package com.example.aiassistant.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.aiassistant.domain.model.ModelProfile
import com.example.aiassistant.ui.ProfileTestState
import com.example.aiassistant.ui.SettingsViewModel
import com.example.aiassistant.util.ApiUrl
import java.util.UUID

private data class ProviderPreset(val label: String, val baseUrl: String, val hint: String)

private val PROVIDER_PRESETS = listOf(
    ProviderPreset("DeepSeek", "https://api.deepseek.com/v1", "例如 deepseek-chat / deepseek-reasoner"),
    ProviderPreset("OpenCode Go", "https://opencode.ai/inference/go/openai/v1", "模型名以 OpenCode 控制台列表为准（如 kimi-k3）"),
    ProviderPreset("通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "例如 qwen-plus / qwen-vl-plus"),
    ProviderPreset("Kimi", "https://api.moonshot.cn/v1", "例如 moonshot-v1-8k（以服务商文档为准）"),
    ProviderPreset("OpenAI", "https://api.openai.com/v1", "例如 gpt-4o-mini / gpt-4o"),
)

@Composable
fun ModelEditorDialog(
    initial: ModelProfile?,
    isDefault: Boolean,
    settingsVm: SettingsViewModel,
    onDismiss: () -> Unit,
) {
    val id = remember { initial?.id ?: UUID.randomUUID().toString() }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var baseUrl by remember { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var apiKey by remember { mutableStateOf(initial?.apiKey.orEmpty()) }
    var modelId by remember { mutableStateOf(initial?.modelId.orEmpty()) }
    var supportsVision by remember { mutableStateOf(initial?.supportsVision ?: false) }
    var makeDefault by remember { mutableStateOf(initial == null || isDefault) }
    var showKey by remember { mutableStateOf(false) }
    var showErrors by remember { mutableStateOf(false) }

    val testStates by settingsVm.testStates.collectAsStateWithLifecycle()
    val testState = testStates[id]

    val baseUrlError = ApiUrl.validate(baseUrl)
    val nameError = if (name.isBlank()) "请输入配置名称（例如：DeepSeek）" else null
    val modelError = if (modelId.isBlank()) "请输入模型名" else null

    fun clearTest() {
        if (testStates.containsKey(id)) settingsVm.clearTestResult(id)
    }

    fun buildProfile(): ModelProfile = ModelProfile(
        id = id,
        name = name.trim().ifBlank { modelId.trim().ifBlank { "未命名模型" } },
        baseUrl = baseUrl.trim(),
        apiKey = apiKey.trim(),
        modelId = modelId.trim(),
        supportsVision = supportsVision,
    )

    fun validate(): Boolean {
        showErrors = true
        return nameError == null && baseUrlError == null && modelError == null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (initial == null) "添加 AI 模型" else "编辑 AI 模型",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "支持任何 OpenAI 兼容的 /chat/completions 接口。Base URL 一般以 /v1 结尾（或直接填服务商给的地址）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PROVIDER_PRESETS.forEach { preset ->
                        AssistChip(
                            onClick = {
                                baseUrl = preset.baseUrl
                                clearTest()
                            },
                            label = { Text(preset.label) },
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("配置名称") },
                    placeholder = { Text("例如：DeepSeek") },
                    isError = showErrors && nameError != null,
                    supportingText = if (showErrors && nameError != null) {
                        { Text(nameError) }
                    } else null,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it; clearTest() },
                    singleLine = true,
                    label = { Text("Base URL") },
                    placeholder = { Text("https://api.deepseek.com/v1") },
                    isError = showErrors && baseUrlError != null,
                    supportingText = {
                        Text(
                            if (showErrors && baseUrlError != null) baseUrlError
                            else "也可填写省略 https:// 的地址；远程接口必须使用 HTTPS",
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; clearTest() },
                    singleLine = true,
                    label = { Text("API Key") },
                    placeholder = { Text("sk-...（本地无鉴权服务可留空）") },
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showKey) "隐藏 API Key" else "显示 API Key",
                            )
                        }
                    },
                    supportingText = { Text("使用 Android Keystore 加密保存在本机；导出或编辑配置文件时会以明文写入，请妥善保管") },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it; clearTest() },
                    singleLine = true,
                    label = { Text("模型名") },
                    placeholder = { Text("例如 deepseek-chat / qwen-plus") },
                    isError = showErrors && modelError != null,
                    supportingText = {
                        Text(
                            when {
                                showErrors && modelError != null -> modelError
                                baseUrl.contains("opencode.ai/inference/go") ->
                                    "OpenCode Go：Base URL 用 https://opencode.ai/inference/go/openai/v1；App 会自动附加 x-opencode-session；模型名以控制台列表为准"
                                baseUrl.startsWith("https://dashscope.aliyuncs.com") -> "通义：文本模型如 qwen-plus，图片理解用 qwen-vl-plus"
                                baseUrl.contains("deepseek") -> "DeepSeek：如 deepseek-chat；deepseek-reasoner 会返回思考过程"
                                else -> "模型名以服务商文档为准"
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("支持图片输入（视觉）", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "按所用模型手动勾选；未开启时聊天输入栏不显示图片按钮。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = supportsVision, onCheckedChange = { supportsVision = it })
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("设为默认模型", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "新对话和语音助手默认使用该模型。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = makeDefault, onCheckedChange = { makeDefault = it })
                }

                when (val ts = testState) {
                    ProfileTestState.Testing -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("正在测试连接…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    is ProfileTestState.Done -> {
                        val result = ts.result
                        Text(
                            text = if (result.success) "✓ ${result.message}${result.latencyMs?.let { "（${it}ms）" } ?: ""}" else "✗ ${result.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (result.success) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                        )
                    }
                    null -> Unit
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = {
                            if (validate()) {
                                settingsVm.testProfile(buildProfile())
                            }
                        },
                        enabled = testState != ProfileTestState.Testing,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("测试连接")
                    }
                    Button(
                        onClick = {
                            if (validate()) {
                                settingsVm.saveProfile(buildProfile(), makeDefault)
                                onDismiss()
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("保存")
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text("取消")
                }
                Text(
                    "常见示例：OpenCode Go  https://opencode.ai/inference/go/openai/v1；DeepSeek  https://api.deepseek.com/v1 + deepseek-chat；通义千问  https://dashscope.aliyuncs.com/compatible-mode/v1 + qwen-plus / qwen-vl-plus；Kimi  https://api.moonshot.cn/v1；OpenAI  https://api.openai.com/v1。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
