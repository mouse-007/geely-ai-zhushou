package com.example.aiassistant.ui.components

import androidx.activity.result.ActivityResultLauncher

/**
 * 启动系统选择器但不让 ActivityNotFoundException 等异常闪退。
 * 车机 ROM（如吉利银河 OS）可能没有 DocumentsUI 或相应 Activity。
 */
fun <I> ActivityResultLauncher<I>.launchSafely(input: I): Boolean =
    runCatching { launch(input) }.isSuccess

/**
 * 导入类选择器回退链：OpenDocument → GetContent（部分车机自带文件管理器只响应后者）→ 内置文件选择。
 * @return true 表示成功交给系统选择器；false 表示已调用 [onFallback]。
 */
fun launchImportPicker(
    openDocument: ActivityResultLauncher<Array<String>>,
    getContent: ActivityResultLauncher<String>,
    mimeTypes: Array<String> = arrayOf("*/*"),
    onFallback: () -> Unit,
): Boolean {
    if (openDocument.launchSafely(mimeTypes)) return true
    if (getContent.launchSafely("*/*")) return true
    onFallback()
    return false
}
