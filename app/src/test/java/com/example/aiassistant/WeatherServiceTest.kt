package com.example.aiassistant

import com.example.aiassistant.weather.CurrentWeather
import com.example.aiassistant.weather.DailyWeather
import com.example.aiassistant.weather.ForecastData
import com.example.aiassistant.weather.GeoLocation
import com.example.aiassistant.weather.LocationFailure
import com.example.aiassistant.weather.LocationProvider
import com.example.aiassistant.weather.LocationResult
import com.example.aiassistant.weather.WeatherContextResult
import com.example.aiassistant.weather.WeatherDataSource
import com.example.aiassistant.weather.WeatherFailureKind
import com.example.aiassistant.weather.WeatherIntentParser
import com.example.aiassistant.weather.WeatherRequestException
import com.example.aiassistant.weather.WeatherService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherServiceTest {
    private class FakeLocationProvider(var result: LocationResult) : LocationProvider {
        var calls = 0
        override suspend fun currentGpsLocation(): LocationResult {
            calls++
            return result
        }
    }

    private class FakeDataSource : WeatherDataSource {
        var geocodeHandler: (String) -> GeoLocation? = { null }
        var forecastHandler: (Double, Double) -> ForecastData = { _, _ -> sampleForecast() }
        val geocodeCalls = ArrayList<String>()
        var forecastCalls = 0
        val forecastCoords = ArrayList<Pair<Double, Double>>()
        override suspend fun geocode(name: String): GeoLocation? {
            geocodeCalls += name
            return geocodeHandler(name)
        }

        override suspend fun forecast(latitude: Double, longitude: Double): ForecastData {
            forecastCalls++
            forecastCoords += latitude to longitude
            return forecastHandler(latitude, longitude)
        }
    }

    private val beijing = GeoLocation(
        name = "北京",
        admin1 = "北京市",
        country = "中国",
        latitude = 39.9075,
        longitude = 116.39723,
        timezone = "Asia/Shanghai",
    )
    private val shanghai = GeoLocation(
        name = "上海",
        admin1 = "上海市",
        country = "中国",
        latitude = 31.2304,
        longitude = 121.4737,
        timezone = "Asia/Shanghai",
    )
    private val gps = GeoLocation(
        name = "当前位置",
        latitude = 31.2,
        longitude = 121.4,
        timezone = "Asia/Shanghai",
        isCurrentLocation = true,
        stale = false,
    )

    private fun gpsFailure(kind: LocationFailure, reason: String) =
        LocationResult.Failure(kind, reason)

    private fun service(
        location: FakeLocationProvider,
        data: FakeDataSource = FakeDataSource(),
        now: () -> Long = { 1_000_000L },
    ): WeatherService = WeatherService(
        locationProvider = location,
        client = data,
        parser = WeatherIntentParser(),
        nowMs = now,
    )

    @Test
    fun gpsCurrentLocation_injectsWeatherData() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource()
        val svc = service(loc, data)
        val plan = svc.plan("现在天气怎么样")!!
        assertNull(plan.locationHint)
        assertFalse(plan.isFollowUp)
        svc.noteTurn(plan)
        val ctx = svc.prepareContext(plan)
        assertTrue(ctx is WeatherContextResult.Available)
        val text = (ctx as WeatherContextResult.Available).contextText
        assertTrue(text.contains("来自手机 GPS 定位"))
        assertTrue(text.contains("当前天气"))
        assertTrue(text.contains("零下3度"))
        assertTrue(text.contains("回答要求"))
        assertEquals(1, loc.calls)
        assertEquals(1, data.forecastCalls)
        assertTrue(data.geocodeCalls.isEmpty())
        assertEquals(gps, ctx.location)
    }

    @Test
    fun gpsPermissionDenied_returnsUnavailableGuidance() = runBlocking {
        val loc = FakeLocationProvider(
            gpsFailure(LocationFailure.PERMISSION_DENIED, "未授予精确位置（GPS）权限"),
        )
        val data = FakeDataSource()
        val svc = service(loc, data)
        val plan = svc.plan("现在天气怎么样")!!
        svc.noteTurn(plan)
        val ctx = svc.prepareContext(plan)
        assertTrue(ctx is WeatherContextResult.Unavailable)
        val text = ctx.contextText
        assertTrue(text.contains("【实时天气数据不可用】"))
        assertTrue(text.contains("精确位置"))
        assertTrue(text.contains("北京天气"))
        assertTrue(text.contains("不要"))
        assertEquals(0, data.forecastCalls)
    }

    @Test
    fun gpsDisabledAndTimeout_returnUnavailable() = runBlocking {
        for ((kind, reason) in listOf(
            LocationFailure.GPS_DISABLED to "系统 GPS 定位未开启",
            LocationFailure.TIMEOUT to "GPS 定位超时或暂无可用定位",
            LocationFailure.UNAVAILABLE to "设备不支持定位服务",
        )) {
            val loc = FakeLocationProvider(gpsFailure(kind, reason))
            val svc = service(loc)
            val plan = svc.plan("现在天气怎么样")!!
            svc.noteTurn(plan)
            val ctx = svc.prepareContext(plan)
            assertTrue("$kind 应返回 Unavailable", ctx is WeatherContextResult.Unavailable)
            assertTrue(ctx.contextText.contains(reason))
            assertTrue(ctx.contextText.contains("城市名"))
        }
    }

    @Test
    fun staleGpsLocation_marksPossiblyOutdated() = runBlocking {
        val stale = gps.copy(stale = true)
        val svc = service(FakeLocationProvider(LocationResult.Success(stale)))
        val plan = svc.plan("现在天气怎么样")!!
        svc.noteTurn(plan)
        val ctx = svc.prepareContext(plan) as WeatherContextResult.Available
        assertTrue(ctx.contextText.contains("定位可能不是最新"))
        assertTrue(ctx.contextText.contains("来自手机 GPS 定位"))
    }

    @Test
    fun cityQuery_geocodesAndDoesNotCallGps() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource().apply { geocodeHandler = { if (it == "北京") beijing else null } }
        val svc = service(loc, data)
        val plan = svc.plan("北京明天会下雨吗")!!
        assertEquals("北京", plan.locationHint)
        svc.noteTurn(plan)
        val ctx = svc.prepareContext(plan) as WeatherContextResult.Available
        assertTrue(ctx.contextText.contains("北京"))
        assertTrue(ctx.contextText.contains("用户指定的城市"))
        assertTrue(ctx.contextText.contains("明天"))
        assertEquals(0, loc.calls)
        assertEquals(listOf("北京"), data.geocodeCalls)
        assertEquals(1, data.forecastCalls)
        assertEquals(beijing.latitude to beijing.longitude, data.forecastCoords.single())
    }

    @Test
    fun cityNotFound_returnsUnavailable() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource().apply { geocodeHandler = { null } }
        val svc = service(loc, data)
        val plan = svc.plan("不存在市明天天气")!!
        svc.noteTurn(plan)
        val ctx = svc.prepareContext(plan) as WeatherContextResult.Unavailable
        assertTrue(ctx.contextText.contains("没有找到城市「不存在市」"))
        assertTrue(ctx.contextText.contains("换一个城市名"))
        assertEquals(0, loc.calls)
        assertEquals(0, data.forecastCalls)
    }

    @Test
    fun followUpReusesLastLocationAndCachedForecast() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource().apply {
            geocodeHandler = { if (it == "北京") beijing else if (it == "上海") shanghai else null }
        }
        val svc = service(loc, data)

        val first = svc.plan("北京今天天气怎么样")!!
        svc.noteTurn(first)
        svc.prepareContext(first)

        val second = svc.plan("那明天呢")!!
        assertTrue(second.isFollowUp)
        assertNull(second.locationHint)
        svc.noteTurn(second)
        val ctx = svc.prepareContext(second) as WeatherContextResult.Available
        assertTrue(ctx.contextText.contains("北京"))
        assertTrue(ctx.contextText.contains("明天"))
        assertEquals(listOf("北京"), data.geocodeCalls)
        assertEquals(0, loc.calls)
        assertEquals("同一坐标 10 分钟内复用预报缓存", 1, data.forecastCalls)

        // 明确说另一个城市时覆盖上次地点
        val third = svc.plan("上海天气怎么样")!!
        assertEquals("上海", third.locationHint)
        assertFalse(third.isFollowUp)
        svc.noteTurn(third)
        val ctx3 = svc.prepareContext(third) as WeatherContextResult.Available
        assertTrue(ctx3.contextText.contains("上海"))
        assertEquals(listOf("北京", "上海"), data.geocodeCalls)
        assertEquals(2, data.forecastCalls)
    }

    @Test
    fun gpsLocationReusedForFollowUp() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource()
        val svc = service(loc, data)
        val first = svc.plan("现在天气怎么样")!!
        svc.noteTurn(first)
        svc.prepareContext(first)

        val second = svc.plan("明天会下雨吗")!!
        assertTrue(second.isFollowUp)
        svc.noteTurn(second)
        val ctx = svc.prepareContext(second) as WeatherContextResult.Available
        assertTrue(ctx.contextText.contains("来自手机 GPS 定位"))
        assertTrue(ctx.contextText.contains("明天"))
        assertEquals(1, loc.calls)
        assertEquals(1, data.forecastCalls)
    }

    @Test
    fun nonWeatherTurnClearsFollowUp() = runBlocking {
        val svc = service(FakeLocationProvider(LocationResult.Success(gps)))
        val weather = svc.plan("北京天气怎么样")!!
        svc.noteTurn(weather)
        svc.prepareContext(weather)

        val joke = svc.plan("讲个笑话")
        assertNull(joke)
        svc.noteTurn(joke)
        assertNull("普通对话后「那明天呢」不再当作天气追问", svc.plan("那明天呢"))
    }

    @Test
    fun resetClearsWeatherContext() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource().apply { geocodeHandler = { beijing } }
        val svc = service(loc, data)
        val first = svc.plan("北京天气怎么样")!!
        svc.noteTurn(first)
        svc.prepareContext(first)
        assertEquals(1, data.geocodeCalls.size)

        svc.reset()
        assertNull("reset 后不再复用上次地点", svc.plan("那明天呢"))

        val freshCity = svc.plan("北京天气怎么样")!!
        assertFalse(freshCity.isFollowUp)
        svc.noteTurn(freshCity)
        svc.prepareContext(freshCity)
        assertEquals(0, loc.calls)
        assertEquals("reset 清空地理编码缓存后重新查询", 2, data.geocodeCalls.size)
    }

    @Test
    fun forecastError_returnsUnavailableWithReasonNotThrow() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource().apply {
            forecastHandler = { _, _ -> throw WeatherRequestException(WeatherFailureKind.NETWORK, "天气服务响应超时") }
        }
        val svc = service(loc, data)
        val plan = svc.plan("现在天气怎么样")!!
        svc.noteTurn(plan)
        val ctx = svc.prepareContext(plan)
        assertTrue(ctx is WeatherContextResult.Unavailable)
        assertTrue(ctx.contextText.contains("天气服务响应超时"))
        assertTrue(ctx.contextText.contains("检查手机网络"))
        assertTrue(ctx.contextText.contains("不要自行编造"))
    }

    @Test
    fun geocodeError_returnsUnavailableWithReason() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource().apply {
            geocodeHandler = { throw WeatherRequestException(WeatherFailureKind.NETWORK, "无法连接天气服务器") }
        }
        val svc = service(loc, data)
        val plan = svc.plan("北京天气怎么样")!!
        svc.noteTurn(plan)
        val ctx = svc.prepareContext(plan) as WeatherContextResult.Unavailable
        assertTrue(ctx.contextText.contains("无法连接天气服务器"))
        assertTrue(ctx.contextText.contains("检查手机网络"))
        assertEquals(0, loc.calls)
    }

    @Test
    fun cancellationPropagates() {
        runBlocking {
            val loc = FakeLocationProvider(LocationResult.Success(gps))
            val data = FakeDataSource().apply {
                forecastHandler = { _, _ -> throw CancellationException("cancelled") }
            }
            val svc = service(loc, data)
            val plan = svc.plan("现在天气怎么样")!!
            svc.noteTurn(plan)
            assertThrows(CancellationException::class.java) {
                runBlocking { svc.prepareContext(plan) }
            }
        }
    }

    @Test
    fun forecastCacheExpiresAfterTenMinutes() = runBlocking {
        var now = 1_000_000L
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource()
        val svc = service(loc, data, now = { now })

        val first = svc.plan("现在天气怎么样")!!
        svc.noteTurn(first)
        svc.prepareContext(first)
        assertEquals(1, data.forecastCalls)

        val second = svc.plan("明天会下雨吗")!!
        svc.noteTurn(second)
        svc.prepareContext(second)
        assertEquals(1, data.forecastCalls)

        now += 11 * 60 * 1000L
        val third = svc.plan("后天会下雨吗")!!
        svc.noteTurn(third)
        svc.prepareContext(third)
        assertEquals(2, data.forecastCalls)
    }

    @Test
    fun geocodeCacheAvoidsSecondRequest() = runBlocking {
        val loc = FakeLocationProvider(LocationResult.Success(gps))
        val data = FakeDataSource().apply { geocodeHandler = { beijing } }
        val svc = service(loc, data)
        val first = svc.plan("北京今天天气怎么样")!!
        svc.noteTurn(first)
        svc.prepareContext(first)

        val second = svc.plan("北京明天天气怎么样")!!
        svc.noteTurn(second)
        svc.prepareContext(second)
        assertEquals("24 小时内同一城市复用地理编码缓存", 1, data.geocodeCalls.size)
        assertNotNull(second.locationHint)
    }

    companion object {
        fun sampleForecast(): ForecastData = ForecastData(
            timezone = "Asia/Shanghai",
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
    }
}
