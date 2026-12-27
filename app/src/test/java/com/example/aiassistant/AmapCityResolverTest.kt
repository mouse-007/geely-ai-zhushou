package com.example.aiassistant

import com.example.aiassistant.data.remote.OpenAiClient
import com.example.aiassistant.device.AmapCity
import com.example.aiassistant.device.AmapNavigator
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AmapCityResolverTest {
    private lateinit var server: MockWebServer
    private var nowMs = 1_000_000L
    private lateinit var navigator: AmapNavigator

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        nowMs = 1_000_000L
        navigator = AmapNavigator(
            client = OpenAiClient.defaultClient(),
            baseUrl = server.url("/").toString().trimEnd('/'),
            nowMs = { nowMs },
        )
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun ipLocationReturnsCityAndAdcode() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"status":"1","info":"OK","infocode":"10000","province":"四川省","city":"成都市","adcode":"510100","rectangle":"103.5,31.2;104.8,30.0"}""",
            ),
        )
        val city = navigator.currentCity("testkey")
        assertEquals(AmapCity("510100", "成都市"), city)
        assertEquals("510100", city?.queryValue)
        val path = server.takeRequest().path.orEmpty()
        assertTrue(path.startsWith("/v3/ip?"))
        assertTrue(path.contains("key=testkey"))
    }

    @Test
    fun municipalityFallsBackToProvinceWhenCityEmpty() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"status":"1","info":"OK","province":"北京市","city":[],"adcode":"110000"}""",
            ),
        )
        val city = navigator.currentCity("testkey")
        assertEquals(AmapCity("110000", "北京市"), city)
        // adcode 缺省时使用城市名
        assertEquals("北京市", AmapCity(null, "北京市").queryValue)
        assertEquals("北京市", AmapCity("[]", "北京市").queryValue)
    }

    @Test
    fun cityIsCachedPerKeyWithinTtlAndRefreshedAfterExpiry() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"1","city":"成都市","adcode":"510100"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"1","city":"成都市","adcode":"510100"}"""))
        assertEquals("成都市", navigator.currentCity("testkey")?.name)
        nowMs += 10 * 60 * 1000L
        assertEquals("成都市", navigator.currentCity("testkey")?.name)
        assertEquals(1, server.requestCount)
        // 超过 30 分钟重新请求
        nowMs += 31 * 60 * 1000L
        assertEquals("成都市", navigator.currentCity("testkey")?.name)
        assertEquals(2, server.requestCount)
        // 换 key 不命中缓存
        server.enqueue(MockResponse().setBody("""{"status":"1","city":"北京市","adcode":"110000"}"""))
        assertEquals("北京市", navigator.currentCity("otherkey")?.name)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun invalidKeyOrEmptyResultReturnsNullAndDoesNotBlock() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"0","info":"INVALID_USER_KEY"}"""))
        assertNull(navigator.currentCity("badkey"))
        server.enqueue(MockResponse().setBody("""{"status":"1","province":[],"city":[],"adcode":[]}"""))
        assertNull(navigator.currentCity("testkey"))
        assertNull(navigator.currentCity("   "))
    }

    @Test
    fun networkErrorReturnsNull() = runBlocking {
        server.shutdown()
        assertNull(navigator.currentCity("testkey"))
    }

    @Test
    fun geocodePassesCityToPlaceTextAndGeocodeFallback() = runBlocking {
        // place/text 命中
        server.enqueue(
            MockResponse().setBody("""{"status":"1","pois":[{"name":"人民公园","location":"104.06,30.66"}]}"""),
        )
        val r1 = navigator.geocode("testkey", "人民公园", AmapCity("510100", "成都市"))
        assertTrue(r1 is com.example.aiassistant.device.GeocodeResult.Ok)
        val path1 = server.takeRequest().path.orEmpty()
        assertTrue(path1.startsWith("/v3/place/text?"))
        assertTrue(path1.contains("city=510100"))
        assertTrue(!path1.contains("citylimit="))

        // place/text 无结果 → geocode/geo 也带 city
        server.enqueue(MockResponse().setBody("""{"status":"1","pois":[]}"""))
        server.enqueue(
            MockResponse().setBody("""{"status":"1","geocodes":[{"formatted_address":"四川省成都市人民公园","location":"104.06,30.66"}]}"""),
        )
        val r2 = navigator.geocode("testkey", "人民公园", AmapCity("510100", "成都市"))
        assertTrue(r2 is com.example.aiassistant.device.GeocodeResult.Ok)
        assertTrue(server.takeRequest().path.orEmpty().contains("city=510100"))
        assertTrue(server.takeRequest().path.orEmpty().contains("city=510100"))
    }

    @Test
    fun geocodeWithoutCityDoesNotSendCityParam() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"1","pois":[{"name":"北京","location":"116.40,39.90"}]}"""))
        navigator.geocode("testkey", "北京")
        val path = server.takeRequest().path.orEmpty()
        assertTrue(!path.contains("city="))
    }
}
