package com.example.aiassistant

import com.example.aiassistant.weather.OpenMeteoClient
import com.example.aiassistant.weather.WeatherFailureKind
import com.example.aiassistant.weather.WeatherRequestException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenMeteoClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OpenMeteoClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OpenMeteoClient(
            forecastEndpoint = server.url("/v1/forecast").toString(),
            geocodingEndpoint = server.url("/v1/search").toString(),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun enqueue(code: Int = 200, body: String) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .setHeader("Content-Type", "application/json; charset=utf-8")
                .setBody(body),
        )
    }

    @Test
    fun geocodeChineseCity_parsesAndSendsExpectedParams() {
        enqueue(
            body = """{"results":[{"name":"北京","latitude":39.9075,"longitude":116.39723,"country":"中国","admin1":"北京市","timezone":"Asia/Shanghai"}]}""",
        )
        val loc = runBlocking { client.geocode("北京") }
        assertNotNull(loc)
        loc!!
        assertEquals("北京", loc.name)
        assertEquals("北京市", loc.admin1)
        assertEquals(39.9075, loc.latitude, 0.00001)
        assertEquals(116.39723, loc.longitude, 0.00001)
        assertEquals("Asia/Shanghai", loc.timezone)
        assertFalse(loc.isCurrentLocation)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/search", request.requestUrl?.encodedPath)
        assertEquals("北京", request.requestUrl?.queryParameter("name"))
        assertEquals("1", request.requestUrl?.queryParameter("count"))
        assertEquals("zh", request.requestUrl?.queryParameter("language"))
        assertEquals("json", request.requestUrl?.queryParameter("format"))
        assertTrue(request.getHeader("User-Agent")!!.startsWith("AiVoiceAssistant/"))
    }

    @Test
    fun geocodeDistinguishesSameNameInDifferentProvince() {
        enqueue(
            body = """{"results":[{"name":"北京","latitude":30.72608,"longitude":108.67483,"country":"中国","admin1":"重庆市","timezone":"Asia/Shanghai"}]}""",
        )
        val loc = runBlocking { client.geocode("北京") }!!
        assertEquals("北京（重庆市）", loc.name)
    }

    @Test
    fun geocodeNoResultsReturnsNull() {
        enqueue(body = """{"generationtime_ms":0.07}""")
        assertNull(runBlocking { client.geocode("zzzznotacity") })
    }

    @Test
    fun geocodeHttpErrorThrowsServer() {
        enqueue(code = 503, body = "unavailable")
        val ex = assertThrows(WeatherRequestException::class.java) { runBlocking { client.geocode("北京") } }
        assertEquals(WeatherFailureKind.SERVER, ex.kind)
        assertTrue(ex.message!!.contains("503"))
    }

    @Test
    fun geocodeMalformedJsonThrowsParse() {
        enqueue(body = """{"results":[{"name":"北京","latitude":}""")
        val ex = assertThrows(WeatherRequestException::class.java) { runBlocking { client.geocode("北京") } }
        assertEquals(WeatherFailureKind.PARSE, ex.kind)
    }

    @Test
    fun forecastParsesCurrentAndDaily_andSendsExpectedParams() {
        enqueue(body = FORECAST_JSON)
        val data = runBlocking { client.forecast(39.9, 116.4) }
        assertEquals("Asia/Shanghai", data.timezone)
        assertEquals("2026-12-27T12:15", data.current.time)
        assertEquals(-2.8, data.current.temperature!!, 0.001)
        assertEquals(-7.5, data.current.apparentTemperature!!, 0.001)
        assertEquals(26, data.current.humidity)
        assertEquals(0, data.current.weatherCode)
        assertEquals(5.9, data.current.windSpeedKmh!!, 0.001)
        assertEquals(207.0, data.current.windDirectionDeg!!, 0.001)
        assertEquals(2, data.daily.size)
        assertEquals("2026-12-27", data.daily[0].date)
        assertEquals(1, data.daily[0].weatherCode)
        assertEquals(-0.4, data.daily[0].tempMax!!, 0.001)
        assertEquals(-11.1, data.daily[0].tempMin!!, 0.001)
        assertEquals(10, data.daily[0].precipitationProbabilityMax)
        assertEquals(65, data.daily[1].precipitationProbabilityMax)
        assertEquals(3.2, data.daily[1].precipitationSum!!, 0.001)
        assertEquals(18.6, data.daily[1].windSpeedMaxKmh!!, 0.001)
        assertEquals(2.45, data.daily[0].uvIndexMax!!, 0.001)

        val req = server.takeRequest()
        val url = req.requestUrl!!
        assertEquals("/v1/forecast", url.encodedPath)
        assertEquals("39.9000", url.queryParameter("latitude"))
        assertEquals("116.4000", url.queryParameter("longitude"))
        assertEquals("auto", url.queryParameter("timezone"))
        assertEquals("7", url.queryParameter("forecast_days"))
        assertEquals("celsius", url.queryParameter("temperature_unit"))
        assertTrue(url.queryParameter("current")!!.contains("temperature_2m"))
        assertTrue(url.queryParameter("current")!!.contains("weather_code"))
        assertTrue(url.queryParameter("daily")!!.contains("precipitation_probability_max"))
        assertTrue(url.queryParameter("daily")!!.contains("uv_index_max"))
    }

    @Test
    fun forecastErrorPayloadThrowsServer() {
        enqueue(body = """{"error":true,"reason":"Latitude must be in range"}""")
        val ex = assertThrows(WeatherRequestException::class.java) { runBlocking { client.forecast(999.0, 0.0) } }
        assertEquals(WeatherFailureKind.SERVER, ex.kind)
        assertTrue(ex.message!!.contains("Latitude"))
    }

    @Test
    fun forecastMissingFieldsThrowsParse() {
        enqueue(body = """{"timezone":"Asia/Shanghai","daily":{"time":["2026-12-27"]}}""")
        val ex = assertThrows(WeatherRequestException::class.java) { runBlocking { client.forecast(39.9, 116.4) } }
        assertEquals(WeatherFailureKind.PARSE, ex.kind)
    }

    @Test
    fun networkErrorMappedToNetworkKind() {
        val offline = OpenMeteoClient(
            forecastEndpoint = "http://127.0.0.1:1/v1/forecast",
            geocodingEndpoint = "http://127.0.0.1:1/v1/search",
        )
        val ex = assertThrows(WeatherRequestException::class.java) { runBlocking { offline.geocode("北京") } }
        assertEquals(WeatherFailureKind.NETWORK, ex.kind)
    }

    companion object {
        const val FORECAST_JSON = """{
          "timezone":"Asia/Shanghai",
          "current":{"time":"2026-12-27T12:15","temperature_2m":-2.8,"relative_humidity_2m":26,"apparent_temperature":-7.5,"precipitation":0.0,"weather_code":0,"wind_speed_10m":5.9,"wind_direction_10m":207,"wind_gusts_10m":18.4},
          "daily":{
            "time":["2026-12-27","2026-12-28"],
            "weather_code":[1,61],
            "temperature_2m_max":[-0.4,1.4],
            "temperature_2m_min":[-11.1,-5.4],
            "apparent_temperature_max":[-5.1,-2.8],
            "apparent_temperature_min":[-15.1,-11.0],
            "precipitation_probability_max":[10,65],
            "precipitation_sum":[0.0,3.2],
            "wind_speed_10m_max":[8.4,18.6],
            "uv_index_max":[2.45,2.4]
          }
        }"""
    }
}
