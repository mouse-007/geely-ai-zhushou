package com.example.aiassistant

import com.example.aiassistant.util.ArchiveExtractor
import com.example.aiassistant.util.ArchiveFormat
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveExtractorTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun extractsZipAndSkipsTraversalEntries() {
        val zip = File(temp.root, "model.zip")
        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray())
                zos.closeEntry()
            }
            put("pkg/tokens.txt", "tokens")
            put("pkg/encoder.int8.onnx", "encoder")
            put("../evil.txt", "evil")
            put("/absolute.txt", "evil2")
            put("pkg/../../evil3.txt", "evil3")
        }
        val dest = File(temp.root, "out-zip")
        ArchiveExtractor.extract(zip, dest)
        assertEquals("tokens", File(dest, "pkg/tokens.txt").readText())
        assertEquals("encoder", File(dest, "pkg/encoder.int8.onnx").readText())
        assertFalse(File(temp.root, "evil.txt").exists())
        assertFalse(File(dest.parentFile, "evil3.txt").exists())
    }

    @Test
    fun extractsTarBz2() {
        val archive = File(temp.root, "model.tar.bz2")
        BZip2CompressorOutputStream(FileOutputStream(archive)).use { bz ->
            TarArchiveOutputStream(bz).use { tar ->
                fun put(name: String, content: String) {
                    val bytes = content.toByteArray()
                    val entry = TarArchiveEntry(name)
                    entry.size = bytes.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
                put("nested/model/tokens.txt", "tokens-bz2")
                put("nested/model/encoder.int8.onnx", "encoder-bz2")
                put("../escape.txt", "bad")
            }
        }
        val dest = File(temp.root, "out-tar")
        ArchiveExtractor.extract(archive, dest)
        assertEquals("tokens-bz2", File(dest, "nested/model/tokens.txt").readText())
        assertEquals("encoder-bz2", File(dest, "nested/model/encoder.int8.onnx").readText())
        assertFalse(File(temp.root, "escape.txt").exists())
    }

    @Test
    fun extractSelectedOnlyAcceptedFilesFromZip() {
        val zip = File(temp.root, "selected.zip")
        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            fun put(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray())
                zos.closeEntry()
            }
            put("pkg/model.int8.onnx", "MODEL")
            put("pkg/tokens.txt", "TOKENS")
            put("pkg/test_wavs/0.wav", "WAV")
            put("pkg/README.md", "DOC")
            put("../evil.txt", "EVIL")
            put("other/tokens.txt", "DUPLICATE-IGNORED")
        }
        val dest = File(temp.root, "selected-out")
        val extracted = FileInputStream(zip).use { input ->
            ArchiveExtractor.extractSelected(input, ArchiveFormat.ZIP, dest) { base ->
                base == "tokens.txt" || (base.startsWith("model") && base.endsWith(".onnx"))
            }
        }
        assertEquals(setOf("model.int8.onnx", "tokens.txt"), extracted.map { it.name }.toSet())
        assertEquals("MODEL", File(dest, "model.int8.onnx").readText())
        assertEquals("TOKENS", File(dest, "tokens.txt").readText())
        assertFalse(File(dest, "0.wav").exists())
        assertFalse(File(dest, "README.md").exists())
        assertFalse(File(temp.root, "evil.txt").exists())
    }

    @Test
    fun extractSelectedOnlyAcceptedFilesFromTarBz2() {
        val archive = File(temp.root, "selected.tar.bz2")
        BZip2CompressorOutputStream(FileOutputStream(archive)).use { bz ->
            TarArchiveOutputStream(bz).use { tar ->
                fun put(name: String, content: String) {
                    val bytes = content.toByteArray()
                    val entry = TarArchiveEntry(name)
                    entry.size = bytes.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
                put("nested/model/model.int8.onnx", "MODEL-BZ2")
                put("nested/tokens.txt", "TOKENS-BZ2")
                put("nested/test_wavs/1.wav", "WAV")
                put("../escape.txt", "BAD")
            }
        }
        val dest = File(temp.root, "selected-tar-out")
        val extracted = FileInputStream(archive).use { input ->
            ArchiveExtractor.extractSelected(input, ArchiveFormat.TAR_BZ2, dest) { base ->
                base == "tokens.txt" || (base.startsWith("model") && base.endsWith(".onnx"))
            }
        }
        assertEquals(setOf("model.int8.onnx", "tokens.txt"), extracted.map { it.name }.toSet())
        assertEquals("MODEL-BZ2", File(dest, "model.int8.onnx").readText())
        assertEquals("TOKENS-BZ2", File(dest, "tokens.txt").readText())
        assertFalse(File(dest, "1.wav").exists())
        assertFalse(File(temp.root, "escape.txt").exists())
    }

    @Test
    fun archiveFormatFromNameAndHeader() {
        assertEquals(ArchiveFormat.ZIP, ArchiveExtractor.formatFromName("a.ZIP"))
        assertEquals(ArchiveFormat.TAR_BZ2, ArchiveExtractor.formatFromName("a.tar.bz2"))
        assertEquals(ArchiveFormat.TAR_GZ, ArchiveExtractor.formatFromName("a.tgz"))
        assertEquals(null, ArchiveExtractor.formatFromName("a.tar"))
        assertEquals(ArchiveFormat.TAR_BZ2, ArchiveExtractor.formatFromHeader("BZh9".toByteArray()))
        assertEquals(ArchiveFormat.ZIP, ArchiveExtractor.formatFromHeader(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertEquals(ArchiveFormat.TAR_GZ, ArchiveExtractor.formatFromHeader(byteArrayOf(0x1F, 0x8B.toByte(), 0x08)))
        assertEquals(null, ArchiveExtractor.formatFromHeader(byteArrayOf(1, 2)))
    }

    @Test
    fun extractsSelectedRealAsrArchiveIfProvided() {
        val realPath = System.getenv("ASR_MODEL_ARCHIVE")
        if (realPath.isNullOrBlank()) return
        val archive = File(realPath)
        assertTrue(archive.isFile)
        val dest = File(temp.root, "asr-selected-real")
        val extracted = FileInputStream(archive).use { input ->
            ArchiveExtractor.extractSelected(input, ArchiveFormat.TAR_BZ2, dest) { base ->
                val lower = base.lowercase()
                lower == "tokens.txt" || (lower.startsWith("model") && lower.endsWith(".onnx"))
            }
        }
        val names = extracted.map { it.name }.toSet()
        assertTrue(names.contains("tokens.txt"))
        assertTrue(names.any { it.startsWith("model") && it.endsWith(".onnx") })
        assertFalse(names.any { it.endsWith(".wav") })
        val model = dest.listFiles()?.firstOrNull { it.name.startsWith("model") && it.name.endsWith(".onnx") }
        assertTrue(model != null && model!!.length() > 500_000_000L)
        assertTrue(File(dest, "tokens.txt").length() >= 10_000L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedArchiveType() {
        val file = File(temp.root, "model.rar")
        file.writeText("x")
        ArchiveExtractor.extract(file, File(temp.root, "out"))
    }

    @Test
    fun extractsRealModelArchiveIfProvided() {
        // 仅当环境变量提供了真实的 ASR 压缩包时才跑（常规单元测试不依赖大模型文件）
        val realPath = System.getenv("ASR_MODEL_ARCHIVE")
        if (realPath.isNullOrBlank()) return
        val archive = File(realPath)
        assertTrue(archive.isFile)
        val dest = File(temp.root, "asr-real")
        ArchiveExtractor.extract(archive, dest)
        val files = dest.walkTopDown().filter { it.isFile }.map { it.name }.toSet()
        assertTrue(files.contains("tokens.txt"))
        // FireRedASR2 CTC 为 model*.onnx；旧 Zipformer 模型为 encoder/decoder/joiner
        assertTrue(files.any { it.startsWith("model") && it.endsWith(".onnx") } ||
            (files.any { it.startsWith("encoder") && it.endsWith(".onnx") } &&
                files.any { it.startsWith("decoder") && it.endsWith(".onnx") } &&
                files.any { it.startsWith("joiner") && it.endsWith(".onnx") }))
    }
}
