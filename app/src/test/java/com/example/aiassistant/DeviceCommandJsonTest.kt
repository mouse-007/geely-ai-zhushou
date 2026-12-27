package com.example.aiassistant

import com.example.aiassistant.device.DeviceCommand
import com.example.aiassistant.device.DeviceCommandExtraction
import com.example.aiassistant.device.DeviceCommandJson
import com.example.aiassistant.device.MusicControlAction
import com.example.aiassistant.device.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCommandJsonTest {
    private fun parse(raw: String): DeviceCommandExtraction = DeviceCommandJson.parse(raw)

    @Test
    fun parsesMusicPlayAndControls() {
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.MusicPlay("周杰伦")),
            parse("""{"action":"music_play","query":"周杰伦"}"""),
        )
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.MusicPlay(null)),
            parse("""{"action":"music_play","query":""}"""),
        )
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.MusicPlay(null)),
            parse("""{"action":"music_play"}"""),
        )
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.MusicControl(MusicControlAction.PAUSE)),
            parse("""{"action":"music_control","control":"pause"}"""),
        )
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.MusicControl(MusicControlAction.RESUME)),
            parse("""{"action":"music_control","control":"resume"}"""),
        )
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.MusicControl(MusicControlAction.NEXT)),
            parse("""{"action":"music_control","control":"next"}"""),
        )
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.MusicControl(MusicControlAction.PREVIOUS)),
            parse("""{"action":"music_control","control":"previous"}"""),
        )
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.MusicControl(MusicControlAction.STOP)),
            parse("""{"action":"music_control","control":"stop"}"""),
        )
    }

    @Test
    fun parsesNavigateWithWaypointsAndFences() {
        assertEquals(
            DeviceCommandExtraction.Command(
                DeviceCommand.Navigate(
                    destination = "宽窄巷子",
                    waypoints = listOf("天府广场", "春熙路"),
                    mode = TravelMode.DRIVING,
                    start = null,
                ),
            ),
            parse(
                """```json
                {"action":"navigate","destination":"宽窄巷子","waypoints":["天府广场","春熙路"],"mode":"driving","start":""}
                ```""",
            ),
        )
        // 超过 5 个途经点只取前 5 个；重复项/与终点相同项剔除
        val many = parse(
            """{"action":"navigate","destination":"终点","waypoints":["终点","A","A","B","C","D","E","F"],"mode":"walking","start":"起点"}""",
        )
        assertEquals(
            DeviceCommandExtraction.Command(
                DeviceCommand.Navigate(
                    destination = "终点",
                    waypoints = listOf("A", "B", "C", "D", "E"),
                    mode = TravelMode.WALKING,
                    start = "起点",
                ),
            ),
            many,
        )
        assertEquals(
            DeviceCommandExtraction.Command(
                DeviceCommand.Navigate("公司", mode = TravelMode.TRANSIT),
            ),
            parse("""{"action":"navigate","destination":"公司","mode":"transit"}"""),
        )
        assertEquals(
            DeviceCommandExtraction.Command(
                DeviceCommand.Navigate("公园", mode = TravelMode.RIDING),
            ),
            parse("""{"action":"navigate","destination":"公园","mode":"riding"}"""),
        )
        // 未知 mode 回退驾车
        assertEquals(
            DeviceCommandExtraction.Command(DeviceCommand.Navigate("公园", mode = TravelMode.DRIVING)),
            parse("""{"action":"navigate","destination":"公园","mode":"teleport"}"""),
        )
    }

    @Test
    fun noneAndProseWrappedOutputs() {
        assertEquals(DeviceCommandExtraction.NotACommand, parse("""{"action":"none"}"""))
        assertEquals(DeviceCommandExtraction.NotACommand, parse("好的，结果是 {\"action\":\"none\"} 。"))
        assertEquals(DeviceCommandExtraction.NotACommand, parse("```json\n{\"action\":\"none\"}\n```"))
    }

    @Test
    fun invalidOrIncompleteOutputsAreUnavailable() {
        assertEquals(DeviceCommandExtraction.Unavailable, parse(""))
        assertEquals(DeviceCommandExtraction.Unavailable, parse("我觉得可以"))
        assertEquals(DeviceCommandExtraction.Unavailable, parse("[1,2,3]"))
        assertEquals(DeviceCommandExtraction.Unavailable, parse("""{"action":"navigate"}"""))
        assertEquals(DeviceCommandExtraction.Unavailable, parse("""{"action":"navigate","destination":"  "}"""))
        assertEquals(DeviceCommandExtraction.Unavailable, parse("""{"action":"music_control"}"""))
        assertEquals(DeviceCommandExtraction.Unavailable, parse("""{"action":"music_control","control":"dance"}"""))
        assertEquals(DeviceCommandExtraction.Unavailable, parse("""{"action":"unknown"}"""))
        assertEquals(DeviceCommandExtraction.Unavailable, parse("""{"action":}"""))
    }

    @Test
    fun promptContainsSchemaAndMultiWaypointExample() {
        val p = DeviceCommandJson.SYSTEM_PROMPT
        assertTrue(p.contains("music_play"))
        assertTrue(p.contains("music_control"))
        assertTrue(p.contains("navigate"))
        assertTrue(p.contains("waypoints"))
        assertTrue(p.contains("destination=C"))
        assertTrue(p.contains("途经"))
        assertTrue(p.contains("\"none\""))
    }
}
