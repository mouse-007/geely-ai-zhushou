package com.example.aiassistant

import com.example.aiassistant.util.ImportFiles
import com.example.aiassistant.util.ImportKind
import com.example.aiassistant.util.LocalFileBrowser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ImportFileFilterTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun configAndArchiveExtensionFilters() {
        assertTrue(ImportFiles.isAllowed("config.json", ImportKind.CONFIG))
        assertTrue(ImportFiles.isAllowed("CONFIG.JSON", ImportKind.CONFIG))
        assertTrue(ImportFiles.isAllowed("说明.txt", ImportKind.CONFIG))
        assertFalse(ImportFiles.isAllowed("config.yaml", ImportKind.CONFIG))
        assertFalse(ImportFiles.isAllowed("model.tar.bz2", ImportKind.CONFIG))

        listOf("a.zip", "a.tar.bz2", "a.TAR.BZ2", "a.tbz2", "a.tar.gz", "a.tgz").forEach { name ->
            assertTrue(name, ImportFiles.isAllowed(name, ImportKind.ARCHIVE))
            assertFalse(name, ImportFiles.isAllowed(name, ImportKind.CONFIG))
        }
        assertFalse(ImportFiles.isAllowed("app.apk", ImportKind.ARCHIVE))
        assertFalse(ImportFiles.isAllowed("model.onnx", ImportKind.ARCHIVE))
        assertFalse(ImportFiles.isAllowed(".json", ImportKind.CONFIG))
    }

    @Test
    fun archiveSuffixNormalization() {
        assertEquals(".tar.bz2", ImportFiles.archiveSuffix("sherpa-onnx-fire-red-asr2.tar.bz2"))
        assertEquals(".tar.bz2", ImportFiles.archiveSuffix("MODEL.TAR.BZ2"))
        assertEquals(".zip", ImportFiles.archiveSuffix("model.ZIP"))
        assertEquals(".tar.gz", ImportFiles.archiveSuffix("model.tar.gz"))
        assertEquals(".tgz", ImportFiles.archiveSuffix("model.tgz"))
        assertNull(ImportFiles.archiveSuffix("model.tar"))
        assertNull(ImportFiles.archiveSuffix("model.7z"))
        assertNull(ImportFiles.archiveSuffix(null))
        assertNull(ImportFiles.archiveSuffix("   "))
    }

    @Test
    fun detectArchiveFormatFromMagicBytes() {
        assertEquals(".tar.bz2", ImportFiles.detectArchiveSuffix("BZh9".toByteArray()))
        assertEquals(".zip", ImportFiles.detectArchiveSuffix(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertEquals(".tar.gz", ImportFiles.detectArchiveSuffix(byteArrayOf(0x1F, 0x8B.toByte(), 0x08)))
        assertNull(ImportFiles.detectArchiveSuffix(byteArrayOf(1, 2, 3)))
        assertNull(ImportFiles.detectArchiveSuffix(ByteArray(0)))
        assertNull(ImportFiles.detectArchiveSuffix(null))
    }

    @Test
    fun readHeaderOfFile() {
        val file = File(temp.root, "archive.tar.bz2")
        file.writeBytes("BZh91AY".toByteArray())
        val header = ImportFiles.readHeader(file)
        assertEquals(".tar.bz2", ImportFiles.detectArchiveSuffix(header))
        assertNull(ImportFiles.readHeader(File(temp.root, "missing")))
    }

    @Test
    fun displayNameFallbackFromPath() {
        assertEquals("config.json", ImportFiles.displayNameFromPath("/sdcard/Download/config.json"))
        assertEquals("model.tar.bz2", ImportFiles.displayNameFromPath("file:///sdcard/Download/model.tar.bz2"))
        assertEquals("abc", ImportFiles.displayNameFromPath("/storage/emulated/0/Download/abc/"))
        assertNull(ImportFiles.displayNameFromPath(""))
        assertNull(ImportFiles.displayNameFromPath("   "))
        assertNull(ImportFiles.displayNameFromPath("/"))
        assertNull(ImportFiles.displayNameFromPath(null))
    }

    @Test
    fun localBrowserListsDirsFirstAndFiltersByKind() {
        val dir = temp.newFolder("browser")
        File(dir, "z_folder").mkdir()
        File(dir, "A_folder").mkdir()
        File(dir, ".hidden_dir").mkdir()
        File(dir, "notes.md").writeText("x")
        File(dir, "config.json").writeText("{}")
        File(dir, "b.tar.bz2").writeText("BZh")
        File(dir, "a.ZIP").writeText("PK")
        File(dir, ".hidden.json").writeText("{}")

        val archiveEntries = LocalFileBrowser.listDirectory(dir, ImportKind.ARCHIVE)
        assertEquals(
            listOf("A_folder", "z_folder", "a.ZIP", "b.tar.bz2"),
            archiveEntries.map { it.file.name },
        )
        assertEquals(listOf(true, true, false, false), archiveEntries.map { it.isDirectory })

        val configEntries = LocalFileBrowser.listDirectory(dir, ImportKind.CONFIG)
        assertEquals(listOf("A_folder", "z_folder", "config.json"), configEntries.map { it.file.name })

        var threw = false
        try {
            LocalFileBrowser.listDirectory(File(dir, "missing"), ImportKind.CONFIG)
        } catch (_: IOException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            LocalFileBrowser.listDirectory(File(dir, "config.json"), ImportKind.CONFIG)
        } catch (_: IOException) {
            threw = true
        }
        assertTrue(threw)
    }
}
