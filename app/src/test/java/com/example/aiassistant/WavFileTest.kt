package com.example.aiassistant

import com.example.aiassistant.util.WavFile
import com.example.aiassistant.data.repository.ChatRepository
import com.example.aiassistant.domain.model.Attachment
import com.example.aiassistant.domain.model.ConversationSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavFileTest {
    private fun wavBytes(
        samples: ShortArray,
        sampleRate: Int = 16000,
        channels: Int = 1,
        bits: Int = 16,
        format: Int = 1,
    ): ByteArray {
        val dataSize = samples.size * 2
        val out = ByteArrayOutputStream()
        fun ascii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun le16(v: Int) = out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array())

        ascii("RIFF"); le32(36 + dataSize); ascii("WAVE")
        ascii("fmt "); le32(16); le16(format); le16(channels); le32(sampleRate)
        le32(sampleRate * channels * bits / 8); le16(channels * bits / 8); le16(bits)
        ascii("data"); le32(dataSize)
        for (s in samples) le16(s.toInt())
        return out.toByteArray()
    }

    @Test
    fun readsPcm16Mono() {
        val wav = WavFile.read(ByteArrayInputStream(wavBytes(shortArrayOf(16384, -16384, 0))))
        assertEquals(16000, wav.sampleRate)
        assertEquals(3, wav.samples.size)
        assertEquals(0.5f, wav.samples[0], 0.001f)
        assertEquals(-0.5f, wav.samples[1], 0.001f)
        assertEquals(0f, wav.samples[2], 0.001f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsStereo() {
        WavFile.read(ByteArrayInputStream(wavBytes(shortArrayOf(1, 2), channels = 2)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEightBit() {
        WavFile.read(ByteArrayInputStream(wavBytes(shortArrayOf(1), bits = 8)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonWav() {
        WavFile.read(ByteArrayInputStream("not a wav file at all".toByteArray()))
    }

    @Test
    fun titleGenerationCollapsesWhitespaceAndTruncates() {
        val long = "第一行\n\n第二行 " + "啊".repeat(40)
        val title = ChatRepository.makeTitle(long, emptyList(), ConversationSource.TEXT)
        assertTrue(title.endsWith("…"))
        assertEquals(25, title.length)
        assertTrue(!title.contains("\n"))
        assertEquals("图片对话", ChatRepository.makeTitle("  ", listOf(Attachment("a.jpg")), ConversationSource.TEXT))
        assertEquals("语音对话", ChatRepository.makeTitle("", emptyList(), ConversationSource.VOICE))
        assertEquals("新对话", ChatRepository.makeTitle("", emptyList(), ConversationSource.TEXT))
    }
}
