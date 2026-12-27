package com.example.aiassistant

import com.example.aiassistant.device.AmapPlace
import com.example.aiassistant.device.AmapUriBuilder
import com.example.aiassistant.device.DeviceCommand
import com.example.aiassistant.device.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class AmapUriBuilderTest {
    private fun params(uri: String): Map<String, String> {
        val query = uri.substringAfter("?")
        return query.split("&").associate { pair ->
            val idx = pair.indexOf('=')
            pair.substring(0, idx) to URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        }
    }

    @Test
    fun singleDestinationOmitsStartAndWaypoints() {
        val uri = AmapUriBuilder.build(
            navigate = DeviceCommand.Navigate("宽窄巷子"),
            destination = AmapPlace("宽窄巷子", "104.057", "30.667"),
        )
        assertTrue(uri.startsWith("amapuri://route/plan/?"))
        val p = params(uri)
        assertEquals("AiVoiceAssistant", p["sourceApplication"])
        assertEquals("0", p["dev"])
        assertEquals("0", p["t"])
        assertEquals("104.057", p["dlon"])
        assertEquals("30.667", p["dlat"])
        assertEquals("宽窄巷子", p["dname"])
        assertFalse(p.containsKey("slat"))
        assertFalse(p.containsKey("slon"))
        assertFalse(p.containsKey("vian"))
        assertFalse(uri.contains("宽窄巷子"))
    }

    @Test
    fun multiWaypointsKeepOrderAndUsePipeSeparatedFields() {
        val uri = AmapUriBuilder.build(
            navigate = DeviceCommand.Navigate(
                destination = "人民公园",
                waypoints = listOf("天府广场", "春熙路"),
                mode = TravelMode.DRIVING,
                start = "春熙路",
            ),
            destination = AmapPlace("人民公园", "104.06", "30.66"),
            waypoints = listOf(
                AmapPlace("天府广场", "104.07", "30.67"),
                AmapPlace("春熙路", "104.08", "30.65"),
            ),
            start = AmapPlace("起点 站", "104.01", "30.61"),
        )
        val p = params(uri)
        assertEquals("2", p["vian"])
        assertEquals("104.07|104.08", p["vialons"])
        assertEquals("30.67|30.65", p["vialats"])
        assertEquals("天府广场|春熙路", p["vianames"])
        assertEquals("104.01", p["slon"])
        assertEquals("30.61", p["slat"])
        assertEquals("起点 站", p["sname"])
        assertEquals("104.06", p["dlon"])
        assertEquals("30.66", p["dlat"])
        assertEquals("人民公园", p["dname"])
        assertTrue(uri.contains("sname=%E8%B5%B7%E7%82%B9%20%E7%AB%99"))
    }

    @Test
    fun travelModeMapsToAmapType() {
        val dest = AmapPlace("公司", "104.0", "30.0")
        fun q(mode: TravelMode): Map<String, String> = params(
            AmapUriBuilder.build(DeviceCommand.Navigate("公司", mode = mode), dest),
        )
        assertEquals("0", q(TravelMode.DRIVING)["t"])
        assertEquals("1", q(TravelMode.TRANSIT)["t"])
        assertEquals("2", q(TravelMode.WALKING)["t"])
        assertEquals("3", q(TravelMode.RIDING)["t"])
    }

    @Test
    fun encodesSpecialCharactersWithoutRawSpacesOrPlus() {
        val uri = AmapUriBuilder.build(
            navigate = DeviceCommand.Navigate("A&B 站"),
            destination = AmapPlace("A&B 站", "104.0", "30.0"),
        )
        val p = params(uri)
        assertEquals("A&B 站", p["dname"])
        assertFalse(uri.contains(" "))
        assertFalse(uri.substringAfter("?").contains("+"))
    }
}
