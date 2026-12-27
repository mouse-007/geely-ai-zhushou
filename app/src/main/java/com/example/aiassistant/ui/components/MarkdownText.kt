package com.example.aiassistant.ui.components

import android.graphics.Color
import android.graphics.Typeface
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.delay

/** 用 Markwon 在 Compose 中渲染 Markdown（表格、列表、代码块样式）。 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val linkColor = colors.primary
    val codeTextColor = colors.onSurface
    val codeBgColor = colors.surfaceVariant.copy(alpha = 0.65f)
    val quoteColor = colors.primary.copy(alpha = 0.55f)

    // 流式输出时节流，避免每个 token 都重建一次 Markwon 布局
    var rendered by remember { mutableStateOf(markdown) }
    LaunchedEffect(markdown) {
        if (markdown == rendered) return@LaunchedEffect
        if (rendered.isNotEmpty() && markdown.startsWith(rendered)) {
            delay(60)
        }
        rendered = markdown
    }

    val markwon = remember(context, linkColor, codeTextColor, codeBgColor) {
        Markwon.builder(context)
            .usePlugin(TablePlugin.create(context))
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder
                        .linkColor(linkColor.toArgb())
                        .codeTextColor(codeTextColor.toArgb())
                        .codeBlockTextColor(codeTextColor.toArgb())
                        .codeBlockBackgroundColor(codeBgColor.toArgb())
                        .codeTypeface(Typeface.MONOSPACE)
                        .blockQuoteColor(quoteColor.toArgb())
                }
            })
            .build()
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextView(ctx).apply {
                setTextIsSelectable(true)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setLineSpacing(0f, 1.18f)
                setPadding(0, 0, 0, 0)
                setBackgroundColor(Color.TRANSPARENT)
                movementMethod = LinkMovementMethod.getInstance()
            }
        },
        update = { tv ->
            tv.setTextColor(textColor.toArgb())
            tv.setLinkTextColor(linkColor.toArgb())
            tv.setHintTextColor(colors.onSurfaceVariant.toArgb())
            runCatching { markwon.setMarkdown(tv, rendered) }
        },
    )
}
