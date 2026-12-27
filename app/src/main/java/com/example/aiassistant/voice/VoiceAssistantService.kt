package com.example.aiassistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.aiassistant.App
import com.example.aiassistant.MainActivity
import com.example.aiassistant.R
import com.example.aiassistant.voice.overlay.VoiceOverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 麦克风前台服务：承载离线唤醒、连续对话与常驻通知。 */
class VoiceAssistantService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: VoiceSessionController
    private lateinit var overlay: VoiceOverlayController
    private var wakeLock: PowerManager.WakeLock? = null
    private var notificationJob: Job? = null
    private var overlayJob: Job? = null
    private var lastOverlayEnabled = true
    private var inForeground = false

    override fun onCreate() {
        super.onCreate()
        val container = (application as App).container
        controller = container.voiceController
        overlay = VoiceOverlayController(this)
        createNotificationChannel()
        notificationJob = serviceScope.launch {
            controller.uiState
                .map { NotifKey(it.phase, it.statusText, it.wakeWord) }
                .distinctUntilChanged()
                .collect {
                    if (inForeground) {
                        runCatching {
                            getSystemService(NotificationManager::class.java)
                                .notify(NOTIFICATION_ID, buildNotification(controller.uiState.value))
                        }
                    }
                }
        }
        overlayJob = serviceScope.launch {
            combine(controller.uiState, container.settingsRepository.settings) { state, settings ->
                state to settings.overlayEnabled
            }
                .distinctUntilChanged()
                .collect { (state, enabled) ->
                    lastOverlayEnabled = enabled
                    overlay.render(state, enabled, Settings.canDrawOverlays(this@VoiceAssistantService))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart()
            ACTION_STOP -> handleStopByUser()
            ACTION_INTERRUPT -> controller.interrupt()
            ACTION_RESUME -> controller.resume()
            else -> Unit
        }
        return START_NOT_STICKY
    }

    @SuppressLint("InlinedApi")
    private fun handleStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        val currentState = controller.uiState.value
        val initialNotificationState = if (currentState.phase == VoicePhase.OFF) {
            currentState.copy(statusText = "正在准备语音引擎…")
        } else {
            currentState
        }
        val notification = buildNotification(initialNotificationState)
        val hasPreciseLocation = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val micType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        val locationType = if (hasPreciseLocation) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        val fgTypes = micType or locationType
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgTypes)
                } catch (e: SecurityException) {
                    // 某些系统对 location 类型更严格：回退为仅麦克风类型，不影响唤醒与城市名查天气
                    if (locationType != 0) {
                        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, micType)
                    } else {
                        throw e
                    }
                }
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            inForeground = true
        } catch (e: Exception) {
            stopSelf()
            return
        }
        acquireWakeLock()
        controller.start()
        // 已运行中的服务再次收到 START（如从系统授权页返回）时刷新浮窗权限状态
        overlay.refresh(controller.uiState.value, lastOverlayEnabled, Settings.canDrawOverlays(this))
    }

    private fun handleStopByUser() {
        val container = (application as App).container
        container.applicationScope.launch(Dispatchers.IO) {
            container.settingsRepository.setWakeEnabled(false)
        }
        controller.stop()
        releaseForeground()
        stopSelf()
    }

    override fun onDestroy() {
        notificationJob?.cancel()
        overlayJob?.cancel()
        if (::overlay.isInitialized) overlay.hide()
        serviceScope.cancel()
        controller.stop()
        if (inForeground) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            inForeground = false
        }
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun releaseForeground() {
        if (inForeground) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            inForeground = false
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AiAssistant:VoiceWake").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "语音唤醒",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "语音助手常驻监听与连续对话状态"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(state: VoiceUiState): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_VOICE, true)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_voice)
            .setContentTitle("AI 语音助手")
            .setContentText(state.statusText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(state.statusText))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        when (state.phase) {
            VoicePhase.THINKING -> {
                builder.addAction(0, "取消", servicePendingIntent(ACTION_INTERRUPT, 1))
                builder.addAction(0, "停止语音唤醒", servicePendingIntent(ACTION_STOP, 2))
            }
            VoicePhase.RECOGNIZING -> {
                builder.addAction(0, "取消", servicePendingIntent(ACTION_INTERRUPT, 10))
                builder.addAction(0, "停止语音唤醒", servicePendingIntent(ACTION_STOP, 2))
            }
            VoicePhase.SPEAKING -> {
                builder.addAction(0, "打断", servicePendingIntent(ACTION_INTERRUPT, 3))
                builder.addAction(0, "停止语音唤醒", servicePendingIntent(ACTION_STOP, 4))
            }
            VoicePhase.LISTENING -> {
                builder.addAction(0, "结束本轮", servicePendingIntent(ACTION_INTERRUPT, 5))
                builder.addAction(0, "停止语音唤醒", servicePendingIntent(ACTION_STOP, 6))
            }
            VoicePhase.PAUSED -> {
                builder.addAction(0, "恢复", servicePendingIntent(ACTION_RESUME, 7))
                builder.addAction(0, "停止语音唤醒", servicePendingIntent(ACTION_STOP, 8))
            }
            else -> {
                builder.addAction(0, "停止语音唤醒", servicePendingIntent(ACTION_STOP, 9))
            }
        }
        return builder.build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, VoiceAssistantService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private data class NotifKey(val phase: VoicePhase, val statusText: String, val wakeWord: String)

    companion object {
        const val ACTION_START = "com.example.aiassistant.action.START_VOICE"
        const val ACTION_STOP = "com.example.aiassistant.action.STOP_VOICE"
        const val ACTION_INTERRUPT = "com.example.aiassistant.action.INTERRUPT_VOICE"
        const val ACTION_RESUME = "com.example.aiassistant.action.RESUME_VOICE"
        const val EXTRA_OPEN_VOICE = "open_voice"
        private const val CHANNEL_ID = "voice_assistant"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, VoiceAssistantService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, VoiceAssistantService::class.java))
        }
    }
}
