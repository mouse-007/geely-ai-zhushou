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

/** 解压语音模型归档；仅接受 .zip / .tar.bz2 / .tar.gz，并防御路径穿越与超大归档。 */
object ArchiveExtractor {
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
