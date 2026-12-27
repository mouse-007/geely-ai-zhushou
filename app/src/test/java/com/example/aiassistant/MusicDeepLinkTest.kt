package com.example.aiassistant

import com.example.aiassistant.device.MusicApp
import com.example.aiassistant.device.MusicAppController
import com.example.aiassistant.device.MusicControlAction
import com.example.aiassistant.device.MusicDeepLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class MusicDeepLinkTest {
    @Test
    fun registryContainsThreeAppsWithExpectedPackages() {
        assertEquals(listOf("qq", "netease", "qishui"), MusicApp.entries.map { it.id })
        assertEquals("com.tencent.qqmusic", MusicApp.QQ_MUSIC.packageName)
        assertEquals("com.netease.cloudmusic", MusicApp.NETEASE.packageName)
        assertEquals("com.luna.music", MusicApp.QISHUI.packageName)
        assertEquals(MusicApp.QQ_MUSIC, MusicApp.byId("qq"))
        assertEquals(null, MusicApp.byId("auto"))
        assertEquals(null, MusicApp.byId("unknown"))
    }

    @Test
    fun qqMusicSearchUriEncodesJsonKeyword() {
        val uris = MusicDeepLink.searchUris(MusicApp.QQ_MUSIC, "周杰伦")
        assertTrue(uris.first().startsWith("qqmusic://qq.com/ui/search?p="))
        val payload = uris.first().substringAfter("p=")
        val decoded = URLDecoder.decode(payload, "UTF-8")
        assertEquals("""{"keyword":"周杰伦"}""", decoded)
        // 特殊字符需转义为合法 JSON
        val quoted = URLDecoder.decode(
            MusicDeepLink.searchUris(MusicApp.QQ_MUSIC, """A"B\C""").first().substringAfter("p="),
            "UTF-8",
        )
        assertEquals("""{"keyword":"A\"B\\C"}""", quoted)
    }

    @Test
    fun neteaseAndQishuiSearchUris() {
        val netease = MusicDeepLink.searchUris(MusicApp.NETEASE, "七里香")
        assertTrue(netease.first().startsWith("orpheus://search?keyword="))
        val decoded = URLDecoder.decode(netease.first().substringAfter("keyword="), "UTF-8")
        assertEquals("七里香", decoded)
        assertTrue(netease.any { it.startsWith("https://music.163.com/") })
        assertTrue(MusicDeepLink.hasSearchLink(MusicApp.QQ_MUSIC))
        assertTrue(MusicDeepLink.hasSearchLink(MusicApp.NETEASE))
        assertFalse(MusicDeepLink.hasSearchLink(MusicApp.QISHUI))

        val qishui = MusicDeepLink.searchUris(MusicApp.QISHUI, "晴天")
        assertTrue(qishui.isNotEmpty())
        assertEquals("晴天", URLDecoder.decode(qishui.first().substringAfter("keyword="), "UTF-8"))
        // 空查询不构造深链
        assertTrue(MusicDeepLink.searchUris(MusicApp.QQ_MUSIC, "  ").isEmpty())
    }

    @Test
    fun mediaControlMapsToSystemKeyCodes() {
        val codes = MusicControlAction.entries.associateWith { MusicAppController.keyCodeFor(it) }
        assertEquals(5, codes.values.toSet().size)
        // 与 android.view.KeyEvent 的媒体键常量一致（纯整数，单测不依赖 Android 运行时）
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, codes[MusicControlAction.PAUSE])
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PLAY, codes[MusicControlAction.RESUME])
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_NEXT, codes[MusicControlAction.NEXT])
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS, codes[MusicControlAction.PREVIOUS])
        assertEquals(android.view.KeyEvent.KEYCODE_MEDIA_STOP, codes[MusicControlAction.STOP])
    }
}
