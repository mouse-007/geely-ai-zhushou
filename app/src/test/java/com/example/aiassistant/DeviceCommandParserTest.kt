package com.example.aiassistant

import com.example.aiassistant.device.DeviceCommand
import com.example.aiassistant.device.DeviceCommandParser
import com.example.aiassistant.device.MusicControlAction
import com.example.aiassistant.device.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCommandParserTest {
    private val parser = DeviceCommandParser()

    @Test
    fun candidateGateMatchesActionLikePhrasesOnly() {
        assertTrue(parser.looksLikeCandidate("播放周杰伦的歌"))
        assertTrue(parser.looksLikeCandidate("来首歌"))
        assertTrue(parser.looksLikeCandidate("下一首"))
        assertTrue(parser.looksLikeCandidate("暂停播放"))
        assertTrue(parser.looksLikeCandidate("导航去宽窄巷子，途经天府广场和春熙路"))
        assertTrue(parser.looksLikeCandidate("先去春熙路再去宽窄巷子"))
        assertTrue(parser.looksLikeCandidate("春熙路怎么走"))
        assertTrue(parser.looksLikeCandidate("放点轻音乐"))
        assertFalse(parser.looksLikeCandidate("今天天气怎么样"))
        assertFalse(parser.looksLikeCandidate("你好"))
        assertFalse(parser.looksLikeCandidate("帮我写一首诗"))
        assertFalse(parser.looksLikeCandidate(""))
    }

    @Test
    fun simpleControlFastPathMatchesCommonControls() {
        assertEquals(MusicControlAction.PAUSE, (parser.parseSimpleControl("暂停") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.PAUSE, (parser.parseSimpleControl("暂停播放") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.PAUSE, (parser.parseSimpleControl("帮我暂停一下") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.RESUME, (parser.parseSimpleControl("继续播放") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.RESUME, (parser.parseSimpleControl("恢复播放") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.NEXT, (parser.parseSimpleControl("下一首") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.NEXT, (parser.parseSimpleControl("播放下一首") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.NEXT, (parser.parseSimpleControl("切歌") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.PREVIOUS, (parser.parseSimpleControl("上一首") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.STOP, (parser.parseSimpleControl("停止播放") as DeviceCommand.MusicControl).action)
        assertEquals(MusicControlAction.STOP, (parser.parseSimpleControl("关闭音乐") as DeviceCommand.MusicControl).action)
        assertNull(parser.parseSimpleControl("播放周杰伦的歌"))
        assertNull(parser.parseSimpleControl("继续"))
        assertNull(parser.parseSimpleControl("导航去宽窄巷子"))
    }

    @Test
    fun localMusicPlayExtraction() {
        assertEquals(DeviceCommand.MusicPlay(null), parser.parseLocal("播放音乐"))
        assertEquals(DeviceCommand.MusicPlay(null), parser.parseLocal("来首歌"))
        assertEquals(DeviceCommand.MusicPlay(null), parser.parseLocal("放首歌"))
        assertEquals(DeviceCommand.MusicPlay(null), parser.parseLocal("放点好听的音乐"))
        assertEquals(DeviceCommand.MusicPlay("周杰伦"), parser.parseLocal("播放周杰伦的歌"))
        assertEquals(DeviceCommand.MusicPlay("周杰伦"), parser.parseLocal("我想听周杰伦的歌"))
        assertEquals(DeviceCommand.MusicPlay("周杰伦"), parser.parseLocal("给我放首周杰伦的歌"))
        assertEquals(DeviceCommand.MusicPlay("七里香"), parser.parseLocal("来一首七里香"))
        assertEquals(DeviceCommand.MusicPlay("晴天"), parser.parseLocal("帮我放晴天"))
        assertEquals(DeviceCommand.MusicPlay("周杰伦的晴天"), parser.parseLocal("播放周杰伦的晴天"))
        assertNull(parser.parseLocal("今天天气怎么样"))
    }

    @Test
    fun singleDestinationNavigation() {
        assertEquals(DeviceCommand.Navigate("宽窄巷子"), parser.parseLocal("导航去宽窄巷子"))
        assertEquals(DeviceCommand.Navigate("宽窄巷子"), parser.parseLocal("导航到宽窄巷子怎么走"))
        assertEquals(DeviceCommand.Navigate("春熙路"), parser.parseLocal("带我去春熙路"))
        assertEquals(DeviceCommand.Navigate("春熙路"), parser.parseLocal("春熙路怎么走"))
        assertEquals(DeviceCommand.Navigate("人民公园"), parser.parseLocal("去人民公园的路线"))
        assertEquals(DeviceCommand.Navigate("成都东站"), parser.parseLocal("导航到成都东站"))
        assertEquals(DeviceCommand.Navigate("公司", mode = TravelMode.WALKING), parser.parseLocal("步行去公司"))
        assertEquals(DeviceCommand.Navigate("公司", mode = TravelMode.RIDING), parser.parseLocal("骑车去公司"))
        assertEquals(DeviceCommand.Navigate("公司", mode = TravelMode.TRANSIT), parser.parseLocal("坐地铁去公司"))
        assertNull(parser.parseLocal("导航"))
        assertNull(parser.parseLocal("导航去"))
        assertNull(parser.parseLocal("今天天气怎么样"))
    }

    @Test
    fun multiWaypointNavigationForms() {
        assertEquals(
            DeviceCommand.Navigate("宽窄巷子", listOf("天府广场", "春熙路")),
            parser.parseLocal("导航去宽窄巷子，途经天府广场和春熙路"),
        )
        assertEquals(
            DeviceCommand.Navigate("宽窄巷子", listOf("天府广场", "春熙路")),
            parser.parseLocal("导航去宽窄巷子经过天府广场、春熙路"),
        )
        assertEquals(
            DeviceCommand.Navigate("宽窄巷子", listOf("天府广场", "春熙路")),
            parser.parseLocal("先去天府广场再去春熙路最后到宽窄巷子"),
        )
        assertEquals(
            DeviceCommand.Navigate("人民公园", listOf("天府广场", "宽窄巷子"), start = "春熙路"),
            parser.parseLocal("从春熙路出发，途经天府广场和宽窄巷子，到人民公园"),
        )
        assertEquals(
            DeviceCommand.Navigate("宽窄巷子", listOf("和平路")),
            parser.parseLocal("导航去宽窄巷子，途经和平路"),
        )
        assertEquals(
            DeviceCommand.Navigate("人民公园", start = "春熙路"),
            parser.parseLocal("从春熙路到人民公园"),
        )
        // 途经点顺序保持
        assertEquals(
            DeviceCommand.Navigate("人民公园", listOf("B", "A", "C")),
            parser.parseLocal("导航去人民公园途经B、A和C"),
        )
    }
}
