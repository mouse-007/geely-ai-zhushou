package com.example.aiassistant.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.example.aiassistant.domain.model.Attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** 把用户选择的图片压缩后保存到应用私有目录；发送时再转成 data URL。 */
class AttachmentStore(private val context: Context) {
    private val dir: File = File(context.filesDir, "attachments").apply { mkdirs() }

    fun file(attachment: Attachment): File = File(dir, attachment.path)

    suspend fun importImage(uri: Uri): Result<Attachment> = withContext(Dispatchers.IO) {
        runCatching {
            val bitmap = decodeScaled(uri) ?: error("无法读取图片")
            val name = "${UUID.randomUUID()}.jpg"
            val outFile = File(dir, name)
            val width = bitmap.width
            val height = bitmap.height
            try {
                FileOutputStream(outFile).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)) {
                        error("图片压缩失败")
                    }
                }
            } finally {
                bitmap.recycle()
            }
            Attachment(path = name, mime = "image/jpeg", width = width, height = height)
        }
    }

    fun readAsDataUrl(attachment: Attachment): String? {
        val f = file(attachment)
        if (!f.isFile) return null
        return try {
            val bytes = f.readBytes()
            val b64 = Base64.getEncoder().encodeToString(bytes)
            "data:${attachment.mime};base64,$b64"
        } catch (_: Exception) {
            null
        }
    }

    fun delete(attachment: Attachment) {
        runCatching { file(attachment).delete() }
    }

    fun deleteAll(attachments: List<Attachment>) {
        attachments.forEach { delete(it) }
    }

    private fun decodeScaled(uri: Uri): Bitmap? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                if (w > 0 && h > 0) {
                    val scale = minOf(1f, MAX_EDGE.toFloat() / max(w, h).toFloat())
                    if (scale < 1f) {
                        decoder.setTargetSize(
                            (w * scale).roundToInt().coerceAtLeast(1),
                            (h * scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                }
            }
        } else {
            decodeScaledLegacy(uri)
        }
    }

    private fun decodeScaledLegacy(uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        val maxEdge = max(decoded.width, decoded.height)
        if (maxEdge <= MAX_EDGE) return decoded
        val scale = MAX_EDGE.toFloat() / maxEdge.toFloat()
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).roundToInt().coerceAtLeast(1),
            (decoded.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    companion object {
        private const val MAX_EDGE = 1568
    }
}
