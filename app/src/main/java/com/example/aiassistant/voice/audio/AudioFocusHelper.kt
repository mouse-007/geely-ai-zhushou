package com.example.aiassistant.voice.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * 语音会话期间申请短暂音频焦点（AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK：压低其他媒体音量而不是暂停），
 * 回待唤醒 / 暂停 / 停止服务时释放，让其他媒体恢复原音量。
 */
class AudioFocusHelper(
    context: Context,
    private val onFocusLost: (permanent: Boolean) -> Unit,
    private val onFocusGained: () -> Unit,
) {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null
    private var hasFocus = false

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                onFocusLost(true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                hasFocus = false
                onFocusLost(false)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                onFocusGained()
            }
        }
    }

    fun request(): Boolean {
        if (hasFocus) return true
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(listener)
            .build()
        request = req
        val result = audioManager.requestAudioFocus(req)
        hasFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasFocus
    }

    fun abandon() {
        request?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        request = null
        hasFocus = false
    }
}
