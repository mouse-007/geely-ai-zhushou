package com.example.aiassistant.util

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

enum class ArchiveFormat { ZIP, TAR_BZ2, TAR_GZ }

/** 解压语音模型归档；仅接受 .zip / .tar.bz2 / .tar.gz，并防御路径穿越与超大归档。 */
object ArchiveExtractor {
    fun formatFromName(name: String?): ArchiveFormat? = when (ImportFiles.archiveSuffix(name)) {
        ".zip" -> ArchiveFormat.ZIP
        ".tar.bz2", ".tbz2" -> ArchiveFormat.TAR_BZ2
        ".tar.gz", ".tgz" -> ArchiveFormat.TAR_GZ
        else -> null
    }

    fun formatFromHeader(header: ByteArray?): ArchiveFormat? = when (ImportFiles.detectArchiveSuffix(header)) {
        ".zip" -> ArchiveFormat.ZIP
        ".tar.bz2" -> ArchiveFormat.TAR_BZ2
        ".tar.gz" -> ArchiveFormat.TAR_GZ
        else -> null
    }

    /**
     * 流式解压并只保留需要的文件：直接写到目标目录，不生成完整解压副本、不依赖临时压缩包。
     * 仅取条目文件名（扁平化，忽略目录路径），拒绝非法文件名；用于低存储车机导入 ASR 模型。
     */
    fun extractSelected(
        input: InputStream,
        format: ArchiveFormat,
        destDir: File,
        acceptBaseName: (String) -> Boolean,
    ): List<File> {
        val root = destDir.canonicalFile
        root.mkdirs()
        val rootPath = root.toPath()
        val extracted = ArrayList<File>()
        var entries = 0
        var total = 0L

        fun targetFor(rawName: String): File? {
            val base = rawName.replace('\\', '/').substringAfterLast('/').trim()
            if (base.isEmpty() || base == "." || base == ".." || base.contains(':')) return null
            if (!acceptBaseName(base)) return null
            val target = File(root, base)
            val canonical = try {
                target.canonicalFile
            } catch (_: Exception) {
                return null
            }
            if (canonical == root || !canonical.toPath().startsWith(rootPath)) return null
            return target
        }

        when (format) {
            ArchiveFormat.ZIP -> ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++entries > MAX_ENTRIES) throw IllegalArgumentException("压缩包文件数量过多")
                    if (!entry.isDirectory) {
                        val target = targetFor(entry.name)
                        if (target != null && !target.exists()) {
                            total = writeSelected(zip, target, total)
                            extracted += target
                        }
                    }
                    zip.closeEntry()
                }
            }
            ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_GZ -> {
                val buffered = BufferedInputStream(input)
                val compressed: InputStream = if (format == ArchiveFormat.TAR_BZ2) {
                    BZip2CompressorInputStream(buffered, true)
                } else {
                    GzipCompressorInputStream(buffered, true)
                }
                compressed.use { comp ->
                    TarArchiveInputStream(comp).use { tar ->
                        while (true) {
                            val entry = tar.nextEntry ?: break
                            if (++entries > MAX_ENTRIES) throw IllegalArgumentException("压缩包文件数量过多")
                            if (entry.isFile) {
                                val target = targetFor(entry.name)
                                if (target != null && !target.exists()) {
                                    total = writeSelected(tar, target, total)
                                    extracted += target
                                }
                            }
                        }
                    }
                }
            }
        }
        return extracted
    }

    private fun writeSelected(input: InputStream, target: File, copied: Long): Long {
        target.parentFile?.mkdirs()
        var total = copied
        try {
            FileOutputStream(target).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    total += n
                    if (total > MAX_TOTAL_BYTES) throw IllegalArgumentException("解压后文件过大")
                    out.write(buf, 0, n)
                }
            }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
        return total
    }
    private const val MAX_ENTRIES = 10_000
    /** FireRedASR2 CTC int8 的 model.onnx 约 740MB，上限需大于解压后的模型大小。 */
    private const val MAX_TOTAL_BYTES = 1_500L * 1024L * 1024L

    fun extract(archive: File, destDir: File) {
        val name = archive.name.lowercase()
        destDir.mkdirs()
        when {
            name.endsWith(".zip") -> extractZip(archive, destDir)
            name.endsWith(".tar.bz2") || name.endsWith(".tbz2") ->
                extractTar(archive, destDir) { BZip2CompressorInputStream(it, true) }
            name.endsWith(".tar.gz") || name.endsWith(".tgz") ->
                extractTar(archive, destDir) { GzipCompressorInputStream(it, true) }
            else -> throw IllegalArgumentException("仅支持 .zip、.tar.bz2、.tar.gz 模型压缩包")
        }
    }

    private fun extractZip(archive: File, destDir: File) {
        val root = destDir.canonicalFile
        var entries = 0
        var total = 0L
        ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++entries > MAX_ENTRIES) throw IllegalArgumentException("压缩包文件数量过多")
                val target = safeTarget(root, entry.name) ?: continue
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        total = copyLimited(zip, out, total)
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private fun extractTar(
        archive: File,
        destDir: File,
        wrap: (InputStream) -> InputStream,
    ) {
        val root = destDir.canonicalFile
        var entries = 0
        var total = 0L
        wrap(BufferedInputStream(FileInputStream(archive))).use { compressed ->
            TarArchiveInputStream(compressed).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    if (++entries > MAX_ENTRIES) throw IllegalArgumentException("压缩包文件数量过多")
                    if (!entry.isFile && !entry.isDirectory) continue // 忽略符号链接等特殊条目
                    val target = safeTarget(root, entry.name) ?: continue
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            total = copyLimited(tar, out, total)
                        }
                    }
                }
            }
        }
    }

    private fun copyLimited(input: InputStream, out: FileOutputStream, copied: Long): Long {
        val buf = ByteArray(64 * 1024)
        var total = copied
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            total += n
            if (total > MAX_TOTAL_BYTES) throw IllegalArgumentException("解压后文件过大")
            out.write(buf, 0, n)
        }
        return total
    }

    /** 返回 null 表示跳过该条目（绝对路径、路径穿越）；目录项本身允许。 */
    private fun safeTarget(root: File, entryName: String): File? {
        val normalized = entryName.replace('\\', '/')
        if (normalized.isBlank()) return null
        if (normalized.startsWith("/") || normalized.contains(':')) return null
        val parts = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        val target = File(root, parts.joinToString(File.separator))
        val canonical = try {
            target.canonicalFile
        } catch (_: Exception) {
            return null
        }
        if (canonical != root && !canonical.path.startsWith(root.path + File.separator)) return null
        return target
    }
}
