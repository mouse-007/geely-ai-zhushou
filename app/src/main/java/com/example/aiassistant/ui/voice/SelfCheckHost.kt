package com.example.aiassistant.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.aiassistant.ui.SelfCheckUiState
import com.example.aiassistant.ui.VoiceViewModel

@Composable
fun SelfCheckHost(voiceVm: VoiceViewModel) {
    val state by voiceVm.selfCheck.collectAsStateWithLifecycle()
    when (val s = state) {
        SelfCheckUiState.Idle -> Unit
        SelfCheckUiState.Running -> AlertDialog(
            onDismissRequest = {},
            title = { Text("语音自检") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Text("正在检查唤醒词、语音识别与系统播报…")
                }
            },
            confirmButton = {},
        )
        is SelfCheckUiState.Done -> AlertDialog(
            onDismissRequest = { voiceVm.dismissSelfCheck() },
            title = { Text("语音自检结果") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    s.items.forEach { item ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(
                                imageVector = if (item.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = if (item.ok) "通过" else "失败",
                                tint = if (item.ok) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            Column {
                                Text(item.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    item.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Text(
                        "提示：自检使用内置样例音频验证模型能否加载与运行；真实麦克风唤醒效果请以在手机上朗读当前唤醒词为准。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { voiceVm.dismissSelfCheck() }) { Text("关闭") }
            },
        )
    }
}
