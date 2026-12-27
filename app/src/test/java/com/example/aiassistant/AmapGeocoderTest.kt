package com.example.aiassistant

import com.example.aiassistant.data.remote.OpenAiClient
import com.example.aiassistant.device.AmapNavigator
import com.example.aiassistant.device.AmapPlace
import com.example.aiassistant.device.GeocodeResult
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AmapGeocoderTest {
    private lateinit var server: MockWebServer
    private lateinit var navigator: AmapNavigator

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        navigator = AmapNavigator(
            client = OpenAiClient.defaultClient(),
            baseUrl = server.url("/").toString().trimEnd('/'),
        )
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun placeTextSuccessReturnsFirstPoi() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"status":"1","info":"OK","pois":[{"name":"宽窄巷子","location":"104.057,30.667"}]}""",
            ),
        )
        val result = navigator.geocode("testkey", "宽窄巷子")
        assertEquals(GeocodeResult.Ok(AmapPlace("宽窄巷子", "104.057", "30.667")), result)
        val path = server.takeRequest().path.orEmpty()
        assertTrue(path.startsWith("/v3/place/text?"))
        assertTrue(path.contains("key=testkey"))
        assertTrue(path.contains("keywords="))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun fallsBackToGeocodeWhenPoiEmpty() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"1","info":"OK","pois":[]}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"status":"1","info":"OK","geocodes":[{"formatted_address":"北京市东城区天安门","location":"116.397,39.908"}]}""",
            ),
        )
        val result = navigator.geocode("testkey", "天安门")
        assertEquals(
            GeocodeResult.Ok(AmapPlace("北京市东城区天安门", "116.397", "39.908")),
            result,
        )
        assertEquals("/v3/place/text", server.takeRequest().path.orEmpty().substringBefore("?"))
        val second = server.takeRequest().path.orEmpty()
        assertTrue(second.startsWith("/v3/geocode/geo?"))
        assertTrue(second.contains("address="))
    }

    @Test
    fun invalidKeyReturnsKeyHintWithoutFallback() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"0","info":"INVALID_USER_KEY"}"""))
        val result = navigator.geocode("badkey", "北京")
        assertTrue(result is GeocodeResult.Failed)
        result as GeocodeResult.Failed
        assertTrue(result.invalidKey)
        assertTrue(result.message.contains("Key"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun quotaErrorSurfacesAfterFallbackAttempt() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"0","info":"DAILY_QUERY_OVER_LIMIT"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"0","info":"DAILY_QUERY_OVER_LIMIT"}"""))
        val result = navigator.geocode("testkey", "北京")
        assertTrue(result is GeocodeResult.Failed)
        result as GeocodeResult.Failed
        assertTrue(result.message.contains("配额"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun notFoundReturnsFriendlyMessage() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"1","info":"OK","pois":[]}"""))
        server.enqueue(MockResponse().setBody("""{"status":"1","info":"OK","geocodes":[]}"""))
        val result = navigator.geocode("testkey", "不存在的地方")
        assertTrue(result is GeocodeResult.Failed)
        assertTrue((result as GeocodeResult.Failed).message.contains("没有找到"))
        assertTrue(result.message.contains("不存在的地方"))
    }

    @Test
    fun blankKeyRejectedWithoutNetworkCall() = runBlocking {
        val result = navigator.geocode("   ", "北京")
        assertTrue(result is GeocodeResult.Failed)
        assertTrue((result as GeocodeResult.Failed).message.contains("高德 Web 服务 Key"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun networkFailureReturnsNetworkHint() = runBlocking {
        server.shutdown()
        val result = navigator.geocode("testkey", "北京")
        assertTrue(result is GeocodeResult.Failed)
        assertTrue((result as GeocodeResult.Failed).message.contains("网络"))
    }
}
