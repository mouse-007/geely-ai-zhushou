package com.example.aiassistant.voice.model

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.aiassistant.data.remote.OpenAiClient
import com.example.aiassistant.util.ArchiveExtractor
import com.example.aiassistant.util.ImportFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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

    fun hasAsrModel(): Boolean {
        val model = File(asrDir, SpeechModels.ASR_MODEL)
        val tokens = File(asrDir, SpeechModels.ASR_TOKENS)
        val marker = File(asrDir, SpeechModels.ASR_MARKER)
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
            val free = runCatching { StatFs(root.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            if (free < SpeechModels.ASR_MIN_FREE_BYTES) {
                throw IOException("存储空间不足：下载并解压需要约 1.5GB 可用空间，请清理后再试")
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
                installAsrFromArchive(part)
            } finally {
                part.delete()
            }
        }
    }

    /** 从用户选择的 zip / tar.bz2 压缩包导入 ASR 模型（支持 content:// 与内置选择器的 file://）。 */
    suspend fun importAsrArchive(uri: Uri) {
        withContext(Dispatchers.IO) {
            val displayName = queryDisplayName(uri)
            val nameSuffix = ImportFiles.archiveSuffix(displayName)
            val cache = File(context.cacheDir, "speech_models").apply { mkdirs() }
            val stamp = System.currentTimeMillis()
            var temp: File? = null
            try {
                if (nameSuffix != null) {
                    val file = File(cache, "import_$stamp$nameSuffix")
                    temp = file
                    copyUriToFile(uri, file)
                } else {
                    // 车机/第三方文件管理器可能不返回文件名或扩展名：按文件头识别压缩格式
                    val probe = File(cache, "import_$stamp.tmp")
                    temp = probe
                    copyUriToFile(uri, probe)
                    val detected = ImportFiles.detectArchiveSuffix(ImportFiles.readHeader(probe))
                        ?: throw IllegalArgumentException("仅支持 .zip、.tar.bz2、.tar.gz 模型压缩包")
                    val renamed = File(cache, "import_$stamp$detected")
                    if (probe.renameTo(renamed)) {
                        temp = renamed
                    } else {
                        throw IOException("重命名临时文件失败")
                    }
                }
                installAsrFromArchive(temp)
            } finally {
                temp?.delete()
            }
        }
    }

    private fun copyUriToFile(uri: Uri, dest: File) {
        if (uri.scheme == "file") {
            val src = uri.path?.let { File(it) } ?: throw IOException("文件路径无效")
            if (!src.isFile) throw IOException("文件不存在或不可读")
            src.inputStream().use { input ->
                FileOutputStream(dest).use { out -> input.copyTo(out, 64 * 1024) }
            }
            return
        }
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { out -> input.copyTo(out, 64 * 1024) }
        } ?: throw IOException("无法读取所选文件")
    }

    private fun installAsrFromArchive(archive: File) {
        val stamp = System.currentTimeMillis()
        val extractDir = File(context.cacheDir, "asr_extract_$stamp").apply {
            deleteRecursively()
            mkdirs()
        }
        val staging = File(context.cacheDir, "asr_staging_$stamp").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            ArchiveExtractor.extract(archive, extractDir)
            val found = findAsrFiles(extractDir)
                ?: throw IOException("压缩包中未找到 FireRedASR2 CTC 模型文件（需要 model*.onnx 与 tokens.txt）")
            copyFile(found.model, File(staging, SpeechModels.ASR_MODEL))
            copyFile(found.tokens, File(staging, SpeechModels.ASR_TOKENS))
            File(staging, SpeechModels.ASR_MARKER).writeText(SpeechModels.ASR_MODEL_ID, Charsets.UTF_8)
            if (asrDir.exists()) asrDir.deleteRecursively()
            root.mkdirs()
            if (!staging.renameTo(asrDir)) {
                staging.copyRecursively(asrDir, overwrite = true)
            }
            if (!hasAsrModel()) throw IOException("安装语音识别模型失败，请检查模型文件是否完整（model.onnx 约 740MB）")
        } finally {
            extractDir.deleteRecursively()
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private data class FoundAsrFiles(
        val model: File,
        val tokens: File,
    )

    private fun findAsrFiles(rootDir: File): FoundAsrFiles? {
        val all = try {
            rootDir.walkTopDown().filter { it.isFile }.toList()
        } catch (_: Exception) {
            emptyList()
        }
        val candidates = all.filter { it.name.startsWith("model") && it.name.endsWith(".onnx") }
        val model = candidates.firstOrNull { ".int8." in it.name } ?: candidates.firstOrNull() ?: return null
        val tokens = all.firstOrNull { it.name == "tokens.txt" } ?: return null
        return FoundAsrFiles(model, tokens)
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

    private fun copyFile(src: File, dest: File) {
        dest.parentFile?.mkdirs()
        src.inputStream().use { input ->
            FileOutputStream(dest).use { out -> input.copyTo(out, 256 * 1024) }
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
