package com.example.aiassistant.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.example.aiassistant.util.ImportKind
import com.example.aiassistant.util.LocalFileBrowser
import com.example.aiassistant.util.LocalFileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** App 专属外部导入目录（无需存储权限；车机无文件管理器时可通过电脑/adb/文件管理放入文件）。 */
fun appImportDirectory(context: Context): File {
    val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: File(context.filesDir, "Import")
    if (!base.exists()) runCatching { base.mkdirs() }
    return base
}

fun hasPublicStorageAccess(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }
}

fun openAllFilesAccessSettings(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val pkg = Uri.parse("package:${context.packageName}")
    val intents = listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in intents) {
        val ok = runCatching { context.startActivity(intent) }.isSuccess
        if (ok) return
    }
}

private fun buildStorageRoots(context: Context, importDir: File): List<Pair<String, File>> {
    val roots = ArrayList<Pair<String, File>>()
    roots += "App 导入目录" to importDir
    runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }
        .getOrNull()?.let { roots += "系统下载" to it }
    runCatching { Environment.getExternalStorageDirectory() }
        .getOrNull()?.let { roots += "内部存储" to it }
    runCatching {
        val sm = context.getSystemService(StorageManager::class.java) ?: return@runCatching
        for (volume in sm.storageVolumes) {
            val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                volume.directory
            } else {
                val uuid = volume.uuid
                if (!uuid.isNullOrBlank() && uuid != "primary") File("/storage/$uuid") else null
            } ?: continue
            if (!dir.exists()) continue
            val label = runCatching { volume.getDescription(context) }.getOrNull()
                ?.takeIf { it.isNotBlank() && it != "内部共享存储空间" } ?: "可移动存储"
            roots += label to dir
        }
    }
    return roots.distinctBy { it.second.absolutePath }
}

/**
 * 内置文件选择器：不依赖系统 DocumentsUI，供车机等没有可用文件选择器的设备使用。
 * 支持 App 专属目录、公共下载目录、内部存储和可移动/USB 存储卷，并按导入类型过滤文件。
 */
@Composable
fun LocalFilePickerDialog(
    kind: ImportKind,
    title: String,
    onPick: (File) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val importDir = remember { appImportDirectory(context) }
    var currentDir by remember { mutableStateOf(importDir) }
    var entries by remember { mutableStateOf<List<LocalFileEntry>>(emptyList()) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var hasPublicAccess by remember { mutableStateOf(hasPublicStorageAccess(context)) }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPublicAccess = granted || hasPublicStorageAccess(context)
        refreshTick++
    }

    androidx.lifecycle.compose.LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = hasPublicStorageAccess(context)
        if (now != hasPublicAccess) {
            hasPublicAccess = now
            refreshTick++
        }
    }

    val roots = remember(hasPublicAccess) { buildStorageRoots(context, importDir) }

    LaunchedEffect(currentDir, refreshTick) {
        loading = true
        val result = withContext(Dispatchers.IO) {
            runCatching { LocalFileBrowser.listDirectory(currentDir, kind) }
        }
        loading = false
        result.onSuccess {
            entries = it
            loadError = null
        }.onFailure {
            entries = emptyList()
            loadError = it.message ?: "无法读取目录"
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
        ) {
            val maxListHeight = (maxHeight * 0.36f).coerceIn(120.dp, 340.dp)
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDismiss) { Text("关闭") }
                    }

                    if (!hasPublicAccess) {
                        Text(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                "未授予「所有文件访问权限」：当前只能读取 App 专属导入目录。"
                            } else {
                                "未授予存储读取权限：当前只能读取 App 专属导入目录。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "App 导入目录：${importDir.absolutePath}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    openAllFilesAccessSettings(context)
                                } else {
                                    legacyPermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                                }
                            }) {
                                Text(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "授予所有文件访问" else "授予存储权限")
                            }
                        }
                    } else {
                        Text(
                            "App 导入目录：${importDir.absolutePath}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        roots.forEach { (label, dir) ->
                            AssistChip(
                                onClick = { currentDir = dir },
                                label = { Text(label) },
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            currentDir.absolutePath,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val parent = currentDir.parentFile
                        TextButton(
                            onClick = { parent?.let { currentDir = it } },
                            enabled = parent != null,
                        ) { Text("上一级") }
                    }

                    HorizontalDivider()

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 96.dp, max = maxListHeight),
                    ) {
                        when {
                            loading -> CircularProgressIndicator(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(24.dp),
                                strokeWidth = 2.dp,
                            )
                            loadError != null -> Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    loadError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                TextButton(onClick = { refreshTick++ }) { Text("重试") }
                            }
                            entries.isEmpty() -> Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    "此目录没有可导入的文件",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    if (kind == ImportKind.CONFIG) "支持 .json / .txt" else "支持 .zip / .tar.bz2 / .tar.gz",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            else -> LazyColumn(modifier = Modifier.fillMaxWidth()) {
                                items(entries, key = { it.file.absolutePath }) { entry ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (entry.isDirectory) currentDir = entry.file else onPick(entry.file)
                                            }
                                            .padding(vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = if (entry.isDirectory) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                            tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                entry.file.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (!entry.isDirectory) {
                                                Text(
                                                    formatFileSize(entry.file.length()),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        if (entry.isDirectory) {
                                            Text("›", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                    }

                    Text(
                        "无系统文件选择器时，可把文件放入 App 导入目录（电脑/adb/文件管理）；Android 11+ 授权后可浏览系统下载目录与 U 盘。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1L shl 10 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
