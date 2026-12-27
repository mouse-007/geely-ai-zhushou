package com.example.aiassistant.voice.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build

/**
 * 16kHz 单声道 PCM16 录音，每次读取固定 512 个采样（32ms）。
 * 优先使用 VOICE_COMMUNICATION 并启用硬件 AcousticEchoCanceler（全双工打断需要）；
 * 若设备不支持则回退 VOICE_RECOGNITION，aecEnabled=false。
 */
class AudioCapture(
    private val sampleRate: Int = 16000,
    val frameSamples: Int = 512,
) {
    private var record: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    @Volatile
    private var started = false

    @Volatile
    var aecEnabled: Boolean = false
        private set

    @Volatile
    var usingVoiceCommunication: Boolean = false
        private set

    val audioSessionId: Int get() = record?.audioSessionId ?: 0

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        val created = createRecord()
        usingVoiceCommunication = created.first
        val rec = created.second
        record = rec
        if (usingVoiceCommunication && AcousticEchoCanceler.isAvailable()) {
            aec = runCatching { AcousticEchoCanceler.create(rec.audioSessionId) }.getOrNull()
            aecEnabled = runCatching { aec?.let { it.enabled = true; it.enabled } == true }.getOrDefault(false)
            if (!aecEnabled) {
                runCatching { aec?.release() }
                aec = null
            }
        } else {
            aecEnabled = false
        }
        try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("麦克风启动失败，可能被其他应用占用")
            }
            started = true
        } catch (e: Exception) {
            releaseAec()
            runCatching { rec.release() }
            record = null
            throw e
        }
    }

    /** 阻塞读取一帧，返回实际采样数；出错时抛出 IllegalStateException。 */
    fun read(out: ShortArray): Int {
        val rec = record ?: throw IllegalStateException("麦克风尚未启动")
        val n = rec.read(out, 0, out.size, AudioRecord.READ_BLOCKING)
        if (n < 0) {
            throw IllegalStateException("读取麦克风失败（错误码 $n）")
        }
        return n
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { record?.stop() }
    }

    fun release() {
        stop()
        releaseAec()
        runCatching { record?.release() }
        record = null
        aecEnabled = false
        usingVoiceCommunication = false
    }

    private fun releaseAec() {
        runCatching { aec?.enabled = false }
        runCatching { aec?.release() }
        aec = null
    }

    @SuppressLint("MissingPermission")
    private fun createRecord(): Pair<Boolean, AudioRecord> {
        // 先尝试 VOICE_COMMUNICATION + 硬件回声消除（全双工）；失败再回退 VOICE_RECOGNITION
        val attempt = runCatching { createWithSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION) }
        attempt.getOrNull()?.let { return true to it }
        val fallback = runCatching { createWithSource(MediaRecorder.AudioSource.VOICE_RECOGNITION) }
        fallback.getOrNull()?.let { return false to it }
        throw IllegalStateException("无法初始化麦克风，可能被其他应用占用")
    }

    @SuppressLint("MissingPermission")
    private fun createWithSource(source: Int): AudioRecord {
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) {
            throw IllegalStateException("当前设备不支持 16kHz 录音")
        }
        val bufferBytes = maxOf(minBuffer * 2, frameSamples * 2 * 4)
        val rec = AudioRecord(
            source,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes,
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            throw IllegalStateException("麦克风初始化失败")
        }
        return rec
    }
}
