package com.example.aiassistant

import com.example.aiassistant.weather.CurrentWeather
import com.example.aiassistant.weather.DailyWeather
import com.example.aiassistant.weather.GeoLocation
import com.example.aiassistant.weather.WeatherContextFormatter
import com.example.aiassistant.weather.WeatherPlan
import com.example.aiassistant.weather.WeatherSnapshot
import com.example.aiassistant.weather.WeatherTimeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherContextFormatterTest {
    private val beijing = GeoLocation(
        name = "北京",
        admin1 = "北京市",
        country = "中国",
        latitude = 39.9075,
        longitude = 116.39723,
        timezone = "Asia/Shanghai",
        isCurrentLocation = false,
    )

    private fun snapshot(location: GeoLocation = beijing): WeatherSnapshot = WeatherSnapshot(
        location = location,
        timezone = "Asia/Shanghai",
        fetchedAtMillis = 1_700_000_000_000,
        current = CurrentWeather(
            time = "2026-12-27T12:15",
            temperature = -2.8,
            apparentTemperature = -7.5,
            humidity = 26,
            precipitation = 0.0,
            weatherCode = 0,
            windSpeedKmh = 5.9,
            windDirectionDeg = 207.0,
            windGustsKmh = 18.4,
        ),
        daily = listOf(
            DailyWeather(
                date = "2026-12-27",
                weatherCode = 1,
                tempMax = -0.4,
                tempMin = -11.1,
                precipitationProbabilityMax = 10,
                precipitationSum = 0.0,
                windSpeedMaxKmh = 8.4,
                uvIndexMax = 2.45,
            ),
            DailyWeather(
                date = "2026-12-28",
                weatherCode = 61,
                tempMax = 1.4,
                tempMin = -5.4,
                precipitationProbabilityMax = 65,
                precipitationSum = 3.2,
                windSpeedMaxKmh = 18.6,
                uvIndexMax = 2.4,
            ),
            DailyWeather(
                date = "2026-12-29",
                weatherCode = 2,
                tempMax = 2.2,
                tempMin = -8.0,
                precipitationProbabilityMax = 20,
                precipitationSum = 0.0,
                windSpeedMaxKmh = 7.1,
                uvIndexMax = 2.4,
            ),
        ),
    )

    @Test
    fun wmoDescriptions() {
        assertEquals("晴", WeatherContextFormatter.weatherDescription(0))
        assertEquals("阴", WeatherContextFormatter.weatherDescription(3))
        assertEquals("小雨", WeatherContextFormatter.weatherDescription(61))
        assertEquals("雷阵雨", WeatherContextFormatter.weatherDescription(95))
        assertEquals("未知", WeatherContextFormatter.weatherDescription(null))
        assertTrue(WeatherContextFormatter.weatherDescription(1234).contains("1234"))
    }

    @Test
    fun temperatureFormatting() {
        assertEquals("3度", WeatherContextFormatter.formatTemperature(3.4))
        assertEquals("零下3度", WeatherContextFormatter.formatTemperature(-2.8))
        assertEquals("0度", WeatherContextFormatter.formatTemperature(-0.4))
        assertEquals("未知", WeatherContextFormatter.formatTemperature(null))
    }

    @Test
    fun windAndBeaufort() {
        assertEquals("北风", WeatherContextFormatter.windDirection(0.0))
        assertEquals("东风", WeatherContextFormatter.windDirection(90.0))
        assertEquals("西南风", WeatherContextFormatter.windDirection(207.0))
        assertEquals("北风", WeatherContextFormatter.windDirection(350.0))
        assertEquals(0, WeatherContextFormatter.beaufort(0.5))
        assertEquals(1, WeatherContextFormatter.beaufort(5.9))
        assertEquals(2, WeatherContextFormatter.beaufort(8.4))
        assertEquals(3, WeatherContextFormatter.beaufort(18.6))
        assertEquals(6, WeatherContextFormatter.beaufort(39.0))
        assertEquals(12, WeatherContextFormatter.beaufort(130.0))
        assertEquals(null, WeatherContextFormatter.beaufort(null))
    }

    @Test
    fun contextContainsStructuredDataAndInstructions_notFinalAnswer() {
        val text = WeatherContextFormatter.buildContext(
            snapshot(),
            WeatherPlan(WeatherTimeRange.NOW_TODAY, locationHint = "北京", isFollowUp = false),
        )
        assertTrue(text.contains("【实时天气数据"))
        assertTrue(text.contains("Open-Meteo"))
        assertTrue(text.contains("仅供参考"))
        assertTrue(text.contains("北京"))
        assertTrue(text.contains("用户指定的城市"))
        assertTrue(text.contains("当前和今天"))
        assertTrue(text.contains("晴"))
        assertTrue(text.contains("零下3度"))
        assertTrue(text.contains("湿度 26%"))
        assertTrue(text.contains("西南风"))
        assertTrue(text.contains("未来 3 天逐日预报"))
        assertTrue(text.contains("今天（12-27 周日）"))
        assertTrue(text.contains("明天（12-28 周一）"))
        assertTrue(text.contains("降水概率 65%"))
        assertTrue(text.contains("回答要求"))
        assertTrue(text.contains("不要编造"))
        assertTrue(text.contains("不要向用户照念本段"))
        // 这里只给模型上下文，不应直接生成对用户的成句播报
        assertFalse(text.contains("建议带伞"))
        assertFalse(text.contains("今天天气不错"))
        assertFalse(text.contains("为你播报"))
    }

    @Test
    fun gpsAndStaleNotes() {
        val gps = GeoLocation(
            name = "当前位置",
            latitude = 31.2,
            longitude = 121.4,
            isCurrentLocation = true,
            stale = true,
        )
        val text = WeatherContextFormatter.buildContext(
            snapshot(gps),
            WeatherPlan(WeatherTimeRange.TOMORROW, locationHint = null, isFollowUp = false),
        )
        assertTrue(text.contains("来自手机 GPS 定位"))
        assertTrue(text.contains("定位可能不是最新"))
        assertTrue(text.contains("明天"))
    }

    @Test
    fun unavailableBlockCarriesReasonAndGuidanceWithoutInventingData() {
        val text = WeatherContextFormatter.buildUnavailable(
            reason = "未授予精确位置（GPS）权限",
            guidance = "请引导用户允许精确位置或直接说城市名。",
            plan = WeatherPlan(WeatherTimeRange.NOW_TODAY, locationHint = null, isFollowUp = false),
        )
        assertTrue(text.contains("【实时天气数据不可用】"))
        assertTrue(text.contains("未授予精确位置（GPS）权限"))
        assertTrue(text.contains("请引导用户允许精确位置或直接说城市名。"))
        assertTrue(text.contains("绝对不要自行编造"))
        assertFalse(text.contains("当前天气："))
    }

    @Test
    fun systemPromptAppend() {
        val context = "【实时天气数据】... \n回答要求..."
        assertEquals(context, WeatherContextFormatter.buildSystemPrompt("", context))
        assertEquals(context, WeatherContextFormatter.buildSystemPrompt(null, context))
        assertEquals("你是助手\n\n$context", WeatherContextFormatter.buildSystemPrompt("  你是助手  ", context))
    }
}
