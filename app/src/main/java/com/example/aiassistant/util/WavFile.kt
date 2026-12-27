package com.example.aiassistant.util

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 读取 16kHz、单声道、16-bit PCM 的 WAV，转成 [-1, 1] 的 float 采样，用于语音自检。 */
object WavFile {
    data class Pcm16Wav(val sampleRate: Int, val samples: FloatArray)

    fun read(file: File): Pcm16Wav = BufferedInputStream(FileInputStream(file)).use { read(it) }

    fun read(input: InputStream): Pcm16Wav {
        val bytes = input.readBytes()
        require(bytes.size >= 44) { "WAV 文件过短" }
        require(bytes.copyOfRange(0, 4).decodeToString() == "RIFF") { "不是有效的 WAV 文件" }
        require(bytes.copyOfRange(8, 12).decodeToString() == "WAVE") { "不是有效的 WAV 文件" }

        var pos = 12
        var sampleRate = 0
        var channels = 0
        var bitsPerSample = 0
        var audioFormat = 0
        var dataOffset = -1
        var dataSize = 0

        while (pos + 8 <= bytes.size) {
            val id = bytes.copyOfRange(pos, pos + 4).decodeToString()
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val body = pos + 8
            if (size < 0 || body + size > bytes.size) break
            when (id) {
                "fmt " -> {
                    require(size >= 16) { "WAV fmt 块不完整" }
                    val bb = ByteBuffer.wrap(bytes, body, size).order(ByteOrder.LITTLE_ENDIAN)
                    audioFormat = bb.short.toInt() and 0xFFFF
                    channels = bb.short.toInt() and 0xFFFF
                    sampleRate = bb.int
                    bb.int // byte rate
                    bb.short // block align
                    bitsPerSample = bb.short.toInt() and 0xFFFF
                }
                "data" -> {
                    dataOffset = body
                    dataSize = size
                }
            }
            pos = body + size + (size and 1)
        }

        require(audioFormat == 1) { "仅支持 PCM WAV（format=1）" }
        require(channels == 1) { "语音自检仅支持单声道 WAV（当前 $channels 声道）" }
        require(bitsPerSample == 16) { "语音自检仅支持 16-bit WAV（当前 $bitsPerSample bit）" }
        require(sampleRate > 0 && dataOffset >= 0) { "WAV 缺少 fmt 或 data 块" }

        val frameCount = dataSize / 2
        val samples = FloatArray(frameCount)
        val bb = ByteBuffer.wrap(bytes, dataOffset, frameCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frameCount) {
            samples[i] = bb.short / 32768f
        }
        return Pcm16Wav(sampleRate, samples)
    }
}
