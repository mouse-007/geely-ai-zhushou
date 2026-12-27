package com.example.aiassistant.util

import java.io.File
import java.io.FileInputStream
import java.io.IOException

enum class ImportKind { CONFIG, ARCHIVE }

/** 本地文件选择/导入相关的纯 Kotlin 规则（便于 JVM 单测）。 */
object ImportFiles {
    val CONFIG_EXTENSIONS = listOf(".json", ".txt")
    val ARCHIVE_EXTENSIONS = listOf(".tar.bz2", ".tbz2", ".tar.gz", ".tgz", ".zip")

    fun extensionsFor(kind: ImportKind): List<String> = when (kind) {
        ImportKind.CONFIG -> CONFIG_EXTENSIONS
        ImportKind.ARCHIVE -> ARCHIVE_EXTENSIONS
    }

    fun isAllowed(name: String, kind: ImportKind): Boolean {
        val lower = name.trim().lowercase()
        return extensionsFor(kind).any { lower.endsWith(it) && lower.length > it.length }
    }

    /** 从文件名识别支持的模型压缩包后缀；无法识别返回 null。 */
    fun archiveSuffix(name: String?): String? {
        val lower = name?.trim()?.lowercase() ?: return null
        return ARCHIVE_EXTENSIONS.firstOrNull { lower.endsWith(it) }
    }

    /** 通过文件头识别压缩包类型（车机文件管理器常不返回 DISPLAY_NAME）。 */
    fun detectArchiveSuffix(header: ByteArray?): String? {
        if (header == null) return null
        if (header.size >= 3 &&
            header[0] == 'B'.code.toByte() && header[1] == 'Z'.code.toByte() && header[2] == 'h'.code.toByte()
        ) return ".tar.bz2"
        if (header.size >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()) return ".zip"
        if (header.size >= 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte()) return ".tar.gz"
        return null
    }

    fun readHeader(file: File, bytes: Int = 4): ByteArray? = runCatching {
        FileInputStream(file).use { input ->
            val buf = ByteArray(bytes)
            val n = input.read(buf)
            if (n <= 0) null else buf.copyOf(n)
        }
    }.getOrNull()

    /** 从路径字符串提取显示文件名（用于 file:// URI 或 ContentResolver 无 DISPLAY_NAME 时的回退）。 */
    fun displayNameFromPath(path: String?): String? {
        val trimmed = path?.trim()?.trimEnd('/') ?: return null
        return trimmed.substringAfterLast('/').trim().takeIf { it.isNotEmpty() }
    }
}

data class LocalFileEntry(val file: File, val isDirectory: Boolean)

/** 内置文件选择器的目录列表：目录在前、按名称排序，只保留当前导入类型允许的文件。 */
object LocalFileBrowser {
    fun listDirectory(dir: File, kind: ImportKind): List<LocalFileEntry> {
        if (!dir.exists()) throw IOException("目录不存在")
        if (!dir.isDirectory) throw IOException("不是目录")
        val files = dir.listFiles() ?: throw IOException("无法读取目录（权限不足）")
        val byName = compareBy<File, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val dirs = files.asSequence()
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedWith(byName)
            .map { LocalFileEntry(it, true) }
            .toList()
        val regular = files.asSequence()
            .filter { it.isFile && !it.name.startsWith(".") && ImportFiles.isAllowed(it.name, kind) }
            .sortedWith(byName)
            .map { LocalFileEntry(it, false) }
            .toList()
        return dirs + regular
    }
}
