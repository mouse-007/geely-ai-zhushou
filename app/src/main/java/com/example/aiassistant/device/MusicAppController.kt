package com.example.aiassistant.device

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import java.net.URLEncoder

/** 支持语音点歌/控制的音乐 App。 */
enum class MusicApp(val id: String, val displayName: String, val packageName: String) {
    QQ_MUSIC("qq", "QQ音乐", "com.tencent.qqmusic"),
    NETEASE("netease", "网易云音乐", "com.netease.cloudmusic"),
    QISHUI("qishui", "汽水音乐", "com.luna.music");

    companion object {
        const val AUTO_ID = "auto"
        fun byId(id: String?): MusicApp? = entries.firstOrNull { it.id == id }
    }
}

/** 音乐 App 深链构造（纯 Kotlin，可单测）。 */
object MusicDeepLink {
    fun searchUris(app: MusicApp, query: String): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return when (app) {
            MusicApp.QQ_MUSIC -> {
                val json = """{"keyword":${jsonString(q)}}"""
                listOf(
                    "qqmusic://qq.com/ui/search?p=${encode(json)}",
                    "qqmusic://search?keyword=${encode(q)}",
                )
            }
            MusicApp.NETEASE -> listOf(
                "orpheus://search?keyword=${encode(q)}",
                "https://music.163.com/#/search/m/?s=${encode(q)}",
            )
            MusicApp.QISHUI -> listOf(
                "luna://search?keyword=${encode(q)}",
                "https://music.douyin.com/qishui/search?keyword=${encode(q)}",
            )
        }
    }

    /** 是否配置了可尝试的搜索深链（用于决定播报「搜索」还是「已打开 App 请手动搜索」）。 */
    fun hasSearchLink(app: MusicApp): Boolean = app != MusicApp.QISHUI

    internal fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

/** 调起音乐 App（搜索/主界面）以及通过系统媒体按键控制播放。 */
class MusicAppController(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    sealed interface OpenResult {
        data class Opened(val app: MusicApp, val mode: OpenMode) : OpenResult
        data class NotInstalled(val app: MusicApp?) : OpenResult
        data class Failed(val app: MusicApp) : OpenResult
    }

    enum class OpenMode { SEARCH, HOME }

    fun isInstalled(app: MusicApp): Boolean =
        runCatching { appContext.packageManager.getLaunchIntentForPackage(app.packageName) != null }.getOrDefault(false)

    /** 设置里选定的音乐 App；auto 或无效配置时按 QQ音乐→网易云音乐→汽水音乐 选第一个已安装的。 */
    fun selectedApp(preference: String?): MusicApp? {
        if (preference != null && preference != MusicApp.AUTO_ID) {
            MusicApp.byId(preference)?.let { return it }
        }
        return MusicApp.entries.firstOrNull { isInstalled(it) }
    }

    fun installedApps(): List<MusicApp> = MusicApp.entries.filter { isInstalled(it) }

    /**
     * 执行点歌：有歌名/歌手时优先深链搜索，失败回退打开 App 主界面；无查询时打开主界面。
     * 注意：可能调起外部 Activity，需在 TTS 确认播报结束后调用。
     */
    fun openPlay(preference: String?, query: String?): OpenResult {
        val app = selectedApp(preference) ?: return OpenResult.NotInstalled(null)
        if (!isInstalled(app)) return OpenResult.NotInstalled(app)
        val q = query?.trim().orEmpty()
        if (q.isNotEmpty()) {
            for (uri in MusicDeepLink.searchUris(app, q)) {
                if (tryStart(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(app.packageName))) {
                    return OpenResult.Opened(app, OpenMode.SEARCH)
                }
            }
            // 通用搜索 intent 兜底（部分 App 注册了 ACTION_SEARCH）
            if (tryStart(Intent(Intent.ACTION_SEARCH).setPackage(app.packageName).putExtra(SearchManager.QUERY, q))) {
                return OpenResult.Opened(app, OpenMode.SEARCH)
            }
        }
        return if (launchHome(app)) OpenResult.Opened(app, OpenMode.HOME) else OpenResult.Failed(app)
    }

    /** 发送系统媒体按键控制当前活跃的音乐播放。 */
    fun control(action: MusicControlAction): Boolean {
        val keyCode = keyCodeFor(action)
        return try {
            val am = audioManager ?: return false
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun launchHome(app: MusicApp): Boolean {
        val intent = appContext.packageManager.getLaunchIntentForPackage(app.packageName) ?: return false
        return tryStart(intent)
    }

    private fun tryStart(intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            appContext.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        fun keyCodeFor(action: MusicControlAction): Int = when (action) {
            MusicControlAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MusicControlAction.RESUME -> KeyEvent.KEYCODE_MEDIA_PLAY
            MusicControlAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MusicControlAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MusicControlAction.STOP -> KeyEvent.KEYCODE_MEDIA_STOP
        }
    }
}
