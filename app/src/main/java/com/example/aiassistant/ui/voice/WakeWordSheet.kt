package com.example.aiassistant.ui.voice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.DEFAULT_WAKE_WORD
import com.example.aiassistant.domain.model.PRESET_WAKE_WORDS
import com.example.aiassistant.ui.VoiceViewModel
import com.example.aiassistant.voice.kws.DraftResult
import com.example.aiassistant.voice.kws.TokenResult
import com.example.aiassistant.voice.kws.WakeWordDraft

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WakeWordSheet(
    voiceVm: VoiceViewModel,
    settings: AppSettings?,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val wakeWords = settings?.wakeWords ?: listOf(DEFAULT_WAKE_WORD)
    val activeId = settings?.activeWakeWordId ?: DEFAULT_WAKE_WORD.id

    var input by rememberSaveable { mutableStateOf("") }
    var draft by remember { mutableStateOf<WakeWordDraft?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tokenResult by remember { mutableStateOf<TokenResult?>(null) }

    fun evaluate(text: String) {
        input = text
        if (text.isBlank()) {
            draft = null
            error = null
            tokenResult = null
            return
        }
        when (val result = voiceVm.analyzeWakeWord(text)) {
            is DraftResult.Ok -> {
                draft = result.draft
                val tokens = voiceVm.tokensFor(result.draft)
                tokenResult = tokens
                error = (tokens as? TokenResult.Error)?.message
            }
            is DraftResult.Error -> {
                draft = null
                tokenResult = null
                error = result.message
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("唤醒词", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "输入 2–6 个汉字即可离线使用，无需重新训练。保存后立即生效；当前正在监听时也会重新加载唤醒引擎。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text("已保存的唤醒词", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
            wakeWords.forEach { word ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    RadioButton(
                        selected = word.id == activeId,
                        onClick = { voiceVm.selectWakeWord(word.id) },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(word.text, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            word.pinyin.joinToString(" "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (word.id != DEFAULT_WAKE_WORD.id) {
                        IconButton(onClick = { voiceVm.deleteWakeWord(word.id) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除唤醒词")
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Text("添加新唤醒词", style = MaterialTheme.typography.titleSmall)
            val unusedPresets = PRESET_WAKE_WORDS.filter { p -> wakeWords.none { it.text == p.text } }
            if (unusedPresets.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    unusedPresets.forEach { preset ->
                        AssistChip(
                            onClick = { evaluate(preset.text) },
                            label = { Text("试试：${preset.text}") },
                        )
                    }
                }
            }
            OutlinedTextField(
                value = input,
                onValueChange = { evaluate(it) },
                singleLine = true,
                label = { Text("唤醒词") },
                placeholder = { Text("例如：你好小助手") },
                isError = error != null && input.isNotBlank(),
                supportingText = {
                    Text(
                        when {
                            input.isBlank() -> "2–6 个汉字，仅支持普通话读音"
                            else -> error ?: "支持该唤醒词"
                        },
                        color = if (error != null && input.isNotBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )

            val currentDraft = draft
            if (currentDraft != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    currentDraft.syllables.forEachIndexed { index, syllable ->
                        val canCycle = syllable.options.size > 1
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (canCycle) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = canCycle) {
                                    val next = currentDraft.cycle(index)
                                    draft = next
                                    val tokens = voiceVm.tokensFor(next)
                                    tokenResult = tokens
                                    error = (tokens as? TokenResult.Error)?.message
                                },
                        ) {
                            Text(
                                syllable.reading,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                if (currentDraft.syllables.any { it.options.size > 1 }) {
                    Text(
                        "高亮拼音有多个读音，点击可切换（多音字校正）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val ok = tokenResult as? TokenResult.Ok
                if (ok != null) {
                    Text(
                        "模型词元：${ok.tokens.joinToString(" ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(2.dp))
            Button(
                onClick = {
                    val d = draft
                    if (d != null && tokenResult is TokenResult.Ok) {
                        voiceVm.saveWakeWord(d, activate = true)
                        onDismiss()
                    }
                },
                enabled = draft != null && tokenResult is TokenResult.Ok,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("保存并设为当前唤醒词")
            }
            Text(
                "提示：唤醒词越清晰、越少生僻读音，误唤醒和漏唤醒越少。若正在后台监听，切换后系统会自动重建唤醒引擎。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
