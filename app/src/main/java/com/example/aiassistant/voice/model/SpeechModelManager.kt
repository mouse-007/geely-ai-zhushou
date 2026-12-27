package com.example.aiassistant.voice.model

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.aiassistant.data.remote.OpenAiClient
import com.example.aiassistant.util.ArchiveExtractor
import com.example.aiassistant.util.ArchiveFormat
import com.example.aiassistant.util.ImportFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

object SpeechModels {
    const val KWS_ASSET_DIR = "speech/kws"
    const val VAD_ASSET = "speech/silero_vad.onnx"
    const val KWS_TEST_ASSET = "speech/test/kws_test.wav"
    const val ASR_TEST_ASSET = "speech/test/asr_test.wav"

    const val KWS_ENCODER = "encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val KWS_DECODER = "decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
    const val KWS_JOINER = "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
    const val KWS_TOKENS = "tokens.txt"

    /** FireRedASR2 CTC 离线整句识别模型（普通话 + 四川话等 20+ 汉语方言 + 英语）。 */
    const val ASR_MODEL_ID = "fire-red-asr2-ctc-zh_en-int8-2026-02-25"
    const val ASR_MODEL = "model.onnx"
    const val ASR_TOKENS = "tokens.txt"
    const val ASR_MARKER = "model.id"

    const val ASR_ARCHIVE_NAME = "sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2"
    const val ASR_ARCHIVE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$ASR_ARCHIVE_NAME"
    const val ASR_ARCHIVE_SIZE = 520_516_278L
    const val ASR_ARCHIVE_SHA256 = "1da8b737ecc5e29f36759a4460c754863e7c919a4ba325aea187331fbfc83274"
    const val ASR_MIN_FREE_BYTES = 1_550_000_000L
    /** 流式解压到 staging 只需约 800MB（只解出 model + tokens，不生成完整副本）。 */
    const val ASR_IMPORT_MIN_FREE_BYTES = 850_000_000L
}

data class KwsModelPaths(
    val dir: File,
    val encoder: String,
    val decoder: String,
    val joiner: String,
    val tokens: String,
)

/** FireRedASR2 CTC 只需单个 model.onnx + tokens.txt。 */
data class AsrModelPaths(
    val dir: File,
    val model: String,
    val tokens: String,
)

/** 管理随 APK 打包的 KWS/VAD 模型，以及按需下载/导入的方言 ASR 模型（FireRedASR2 CTC）。 */
class SpeechModelManager(
    private val context: Context,
    private val httpClient: OkHttpClient = OpenAiClient.defaultClient(),
) {
    private val mutex = Mutex()
    private val root = File(context.filesDir, "speech")
    private val kwsDir = File(root, "kws")
    private val asrDir = File(root, "asr")
    private val testDir = File(root, "test")
    private val vadFile = File(root, "silero_vad.onnx")

    fun readKwsTokensFromAssets(): String =
        context.assets.open("${SpeechModels.KWS_ASSET_DIR}/${SpeechModels.KWS_TOKENS}")
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    fun isBundledReady(): Boolean =
        KWS_FILES.all { File(kwsDir, it).isFile && File(kwsDir, it).length() > 0 } &&
            vadFile.isFile && vadFile.length() > 0

    suspend fun ensureBundledModels() = mutex.withLock {
        withContext(Dispatchers.IO) {
            kwsDir.mkdirs()
            testDir.mkdirs()
            if (!isBundledReady()) {
                for (name in KWS_FILES) {
                    copyAsset("${SpeechModels.KWS_ASSET_DIR}/$name", File(kwsDir, name), force = false)
                }
                copyAsset(SpeechModels.VAD_ASSET, vadFile, force = false)
            }
            // 测试音频很小，每次启动覆盖更新，确保自检样例与当前模型匹配
            copyAsset(SpeechModels.KWS_TEST_ASSET, File(testDir, "kws_test.wav"), force = true)
            copyAsset(SpeechModels.ASR_TEST_ASSET, File(testDir, "asr_test.wav"), force = true)
        }
    }

    fun kwsPaths(): KwsModelPaths = KwsModelPaths(
        dir = kwsDir,
        encoder = File(kwsDir, SpeechModels.KWS_ENCODER).absolutePath,
        decoder = File(kwsDir, SpeechModels.KWS_DECODER).absolutePath,
        joiner = File(kwsDir, SpeechModels.KWS_JOINER).absolutePath,
        tokens = File(kwsDir, SpeechModels.KWS_TOKENS).absolutePath,
    )

    fun vadPath(): String = vadFile.absolutePath

    fun kwsTestWav(): File = File(testDir, "kws_test.wav")

    fun asrTestWav(): File = File(testDir, "asr_test.wav")

    fun hasAsrModel(): Boolean = validateAsrDir(asrDir)

    private fun validateAsrDir(dir: File): Boolean {
        val model = File(dir, SpeechModels.ASR_MODEL)
        val tokens = File(dir, SpeechModels.ASR_TOKENS)
        val marker = File(dir, SpeechModels.ASR_MARKER)
        if (!model.isFile || model.length() < 500_000_000L) return false
        if (!tokens.isFile || tokens.length() < 10_000L) return false
        if (!marker.isFile) return false
        return runCatching { marker.readText().trim() == SpeechModels.ASR_MODEL_ID }.getOrDefault(false)
    }

    /** 目录里有旧模型（如 2023 流式模型）但不符合当前 FireRed 模型格式/版本。 */
    fun hasOutdatedAsrModel(): Boolean {
        if (hasAsrModel()) return false
        val files = asrDir.listFiles() ?: return false
        return files.any { it.isFile && it.length() > 0 }
    }

    fun asrPaths(): AsrModelPaths? {
        if (!hasAsrModel()) return null
        return AsrModelPaths(
            dir = asrDir,
            model = File(asrDir, SpeechModels.ASR_MODEL).absolutePath,
            tokens = File(asrDir, SpeechModels.ASR_TOKENS).absolutePath,
        )
    }

    fun writeKeywordsFile(keywordLine: String): File = writeKeywordsFile("keywords.txt", keywordLine)

    fun writeSelfCheckKeywordsFile(keywordLine: String): File =
        writeKeywordsFile("selfcheck_keywords.txt", keywordLine)

    private fun writeKeywordsFile(name: String, keywordLine: String): File {
        root.mkdirs()
        val file = File(root, name)
        val tmp = File(root, "$name.tmp")
        tmp.writeText(keywordLine.trim() + "\n", Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        return file
    }

    suspend fun deleteAsrModel() {
        withContext(Dispatchers.IO) {
            if (asrDir.exists()) asrDir.deleteRecursively()
        }
    }

    /**
     * 下载官方 FireRedASR2 CTC 模型（约 520MB 压缩包 / 740MB 模型文件），支持断点续传、SHA-256 校验。
     * @param onProgress 0..1；在 IO 线程回调。
     */
    suspend fun downloadAsrModel(onProgress: (Float) -> Unit) {
        withContext(Dispatchers.IO) {
            root.mkdirs()
            val free = runCatching { StatFs(root.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            if (free < SpeechModels.ASR_MIN_FREE_BYTES) {
                val freeMb = free / (1024 * 1024)
                throw IOException("存储空间不足：下载并解压需要约 1.5GB 可用空间，当前仅 ${freeMb}MB，请清理后再试")
            }
            val cache = File(context.cacheDir, "speech_models").apply { mkdirs() }
            val part = File(cache, "${SpeechModels.ASR_MODEL_ID}.tar.bz2.part")
            val existing = if (part.isFile) part.length() else 0L
            val builder = Request.Builder().url(SpeechModels.ASR_ARCHIVE_URL)
            val canResume = existing in 1 until SpeechModels.ASR_ARCHIVE_SIZE
            if (canResume) builder.header("Range", "bytes=$existing-")
            val call = httpClient.newCall(builder.build())
            var downloaded = existing
            var total = SpeechModels.ASR_ARCHIVE_SIZE
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (resp.code == 416) {
                            part.delete()
                            throw IOException("下载状态异常，请重试")
                        }
                        throw IOException("下载失败（HTTP ${resp.code}），请检查网络后重试")
                    }
                    val append = resp.code == 206 && existing > 0
                    if (!append && part.exists()) part.delete()
                    downloaded = if (append) existing else 0L
                    val body = resp.body ?: throw IOException("下载失败：响应为空")
                    body.contentLength().takeIf { it > 0 }?.let { len ->
                        total = if (append) existing + len else len
                    }
                    if (!canResume || append) {
                        onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                    body.byteStream().use { input ->
                        FileOutputStream(part, append).use { out ->
                            val buf = ByteArray(64 * 1024)
                            var lastReport = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                downloaded += n
                                val now = System.currentTimeMillis()
                                if (now - lastReport >= 150) {
                                    lastReport = now
                                    onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                    onProgress(1f)
                }
            } catch (e: CancellationException) {
                call.cancel()
                throw e
            } catch (e: IOException) {
                throw e
            }
            if (part.length() <= 0) throw IOException("下载失败：文件为空")
            val sha = sha256(part)
            if (!sha.equals(SpeechModels.ASR_ARCHIVE_SHA256, ignoreCase = true)) {
                part.delete()
                throw IOException("语音模型校验失败，请重试或改用本地导入")
            }
            try {
                part.inputStream().use { input ->
                    installAsrFromStream(input, ArchiveFormat.TAR_BZ2)
                }
            } finally {
                part.delete()
            }
        }
    }

    /**
     * 从用户选择的 zip / tar.bz2 压缩包导入 ASR 模型（直接流式解压，不复制整个压缩包/不生成完整解压副本）。
     * @param onProgress 已读取的压缩包比例 0..1；压缩包大小未知时为 null；在 IO 线程回调。
     */
    suspend fun importAsrArchive(uri: Uri, onProgress: (Float?) -> Unit = {}) {
        withContext(Dispatchers.IO) {
            root.mkdirs()
            val displayName = queryDisplayName(uri)
            val totalBytes = queryArchiveSize(uri)
            val input = openUriStream(uri)
            val tracked: InputStream = if (totalBytes != null && totalBytes > 0) {
                onProgress(0f)
                ImportProgressInputStream(input, totalBytes, onProgress)
            } else {
                onProgress(null)
                input
            }
            BufferedInputStream(tracked, 64 * 1024).use { buffered ->
                val format = ArchiveExtractor.formatFromName(displayName) ?: run {
                    // 车机/第三方文件管理器可能不返回文件名或扩展名：按文件头识别压缩格式
                    buffered.mark(8)
                    val header = ByteArray(4)
                    val n = buffered.read(header)
                    buffered.reset()
                    ArchiveExtractor.formatFromHeader(if (n > 0) header.copyOf(n) else null)
                } ?: throw IllegalArgumentException("仅支持 .zip、.tar.bz2、.tar.gz 模型压缩包")
                installAsrFromStream(buffered, format)
                onProgress(1f)
            }
        }
    }

    private fun queryArchiveSize(uri: Uri): Long? {
        if (uri.scheme == "file") {
            val path = uri.path ?: return null
            return File(path).length().takeIf { it > 0 }
        }
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 按已读取的压缩包字节数上报进度；解压库逐字节读取时也不产生明显开销。 */
    private class ImportProgressInputStream(
        private val delegate: InputStream,
        private val totalBytes: Long,
        private val onProgress: (Float) -> Unit,
    ) : InputStream() {
        private var bytesRead = 0L
        private val reportStep = maxOf(totalBytes / PROGRESS_STEPS, 64L * 1024L)
        private var nextReportAt = reportStep

        private fun advance(count: Int) {
            bytesRead += count
            if (bytesRead >= nextReportAt) {
                while (nextReportAt <= bytesRead) nextReportAt += reportStep
                onProgress((bytesRead.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f))
            }
        }

        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0) advance(1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) advance(n)
            return n
        }

        override fun available(): Int = delegate.available()

        override fun close() = delegate.close()

        private companion object {
            const val PROGRESS_STEPS = 200L
        }
    }

    private fun openUriStream(uri: Uri): InputStream {
        if (uri.scheme == "file") {
            val src = uri.path?.let { File(it) } ?: throw IOException("文件路径无效")
            if (!src.isFile) throw IOException("文件不存在或不可读")
            return src.inputStream()
        }
        return context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
    }

    /**
     * 流式解压安装 FireRedASR2 CTC：只解出 model*.onnx 与 tokens.txt 直接写入 filesDir 下的 staging，
     * 再在同一文件系统内替换 asr 目录。避免旧实现“压缩包复制 + 完整解压 + 再复制 model”约 2–3GB 峰值空间。
     */
    private fun installAsrFromStream(input: InputStream, format: ArchiveFormat) {
        root.mkdirs()
        val free = runCatching { StatFs(root.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (free < SpeechModels.ASR_IMPORT_MIN_FREE_BYTES) {
            val freeMb = free / (1024 * 1024)
            throw IOException("存储空间不足：解压安装模型需要约 850MB 可用空间，当前仅 ${freeMb}MB，请清理后再试")
        }
        val staging = File(root, "asr.staging")
        val backup = File(root, "asr.old")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("无法创建模型临时目录，请检查存储空间")
        try {
            val extracted = try {
                ArchiveExtractor.extractSelected(input, format, staging) { base ->
                    val lower = base.lowercase()
                    lower == SpeechModels.ASR_TOKENS || (lower.startsWith("model") && lower.endsWith(".onnx"))
                }
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: IOException) {
                throw IOException("解压失败：${e.message ?: "压缩包损坏或不完整"}", e)
            }
            val modelCandidates = extracted.filter {
                it.name.startsWith("model") && it.name.endsWith(".onnx")
            }
            val chosen = modelCandidates.firstOrNull { ".int8." in it.name } ?: modelCandidates.firstOrNull()
                ?: throw IOException("压缩包中未找到 FireRedASR2 CTC 模型文件（需要 model*.onnx 与 tokens.txt）")
            val tokens = File(staging, SpeechModels.ASR_TOKENS)
            if (!tokens.isFile || tokens.length() < 10_000L) {
                throw IOException("压缩包中未找到有效的 tokens.txt")
            }
            if (chosen.length() < 500_000_000L) {
                val mb = chosen.length() / (1024 * 1024)
                throw IOException("模型文件不完整（model.onnx 需要约 740MB，实际仅 ${mb}MB）")
            }
            if (chosen.name != SpeechModels.ASR_MODEL) {
                val dest = File(staging, SpeechModels.ASR_MODEL)
                dest.delete()
                if (!chosen.renameTo(dest)) throw IOException("重命名模型文件失败，请检查存储空间")
            }
            staging.listFiles()?.forEach { f ->
                if (f.isFile && f.name != SpeechModels.ASR_MODEL && f.name != SpeechModels.ASR_TOKENS) f.delete()
            }
            File(staging, SpeechModels.ASR_MARKER).writeText(SpeechModels.ASR_MODEL_ID, Charsets.UTF_8)
            if (!validateAsrDir(staging)) {
                throw IOException("安装语音识别模型失败，请检查模型文件是否完整（model.onnx 约 740MB）")
            }
            // 原子替换：旧模型先改名备份，替换失败则恢复，避免旧模型丢失
            backup.deleteRecursively()
            if (asrDir.exists()) {
                if (!asrDir.renameTo(backup)) {
                    if (!asrDir.deleteRecursively()) throw IOException("无法替换旧语音识别模型，请检查存储空间")
                }
            }
            if (!staging.renameTo(asrDir)) {
                if (backup.exists()) backup.renameTo(asrDir)
                throw IOException("保存语音识别模型失败，请检查存储空间")
            }
            backup.deleteRecursively()
        } finally {
            staging.deleteRecursively()
            if (backup.exists() && !asrDir.exists()) backup.renameTo(asrDir)
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        val providerName = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
        if (!providerName.isNullOrBlank()) return providerName
        // file:// URI 或第三方选择器不提供 DISPLAY_NAME 时，从路径/URI 末段取文件名
        return ImportFiles.displayNameFromPath(uri.lastPathSegment ?: uri.path)
    }

    private fun copyAsset(assetPath: String, dest: File, force: Boolean) {
        if (!force && dest.isFile && dest.length() > 0) return
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        context.assets.open(assetPath).use { input ->
            FileOutputStream(tmp).use { out -> input.copyTo(out, 64 * 1024) }
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private val KWS_FILES = listOf(
            SpeechModels.KWS_ENCODER,
            SpeechModels.KWS_DECODER,
            SpeechModels.KWS_JOINER,
            SpeechModels.KWS_TOKENS,
        )
    }
}
