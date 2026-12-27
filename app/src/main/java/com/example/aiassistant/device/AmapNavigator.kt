package com.example.aiassistant.device

import com.example.aiassistant.data.remote.OpenAiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

data class AmapPlace(
    val name: String,
    /** 高德坐标（GCJ-02）经度字符串，如 "104.080" */
    val longitude: String,
    /** 高德坐标（GCJ-02）纬度字符串 */
    val latitude: String,
)

sealed interface GeocodeResult {
    data class Ok(val place: AmapPlace) : GeocodeResult
    data class Failed(val message: String, val invalidKey: Boolean = false) : GeocodeResult
}

/** 当前所在城市（来自高德 IP 定位 /v3/ip）。 */
data class AmapCity(val adcode: String?, val name: String) {
    /** 传给高德地点解析的 city 参数：优先 adcode（更精确），否则城市名。 */
    val queryValue: String
        get() = adcode?.takeIf { it.isNotBlank() && it != "[]" } ?: name
}

/** 高德 Android URI 多途经点路线规划地址构造（纯 Kotlin，可单测）。 */
object AmapUriBuilder {
    const val AMAP_PACKAGE = "com.autonavi.minimap"
    const val SOURCE_APPLICATION = "AiVoiceAssistant"

    /**
     * 生成 `amapuri://route/plan/?...`：
     * - 起点省略时由高德使用当前位置
     * - 多途经点使用 vian / vialons / vialats / vianames（数量一致，`|` 分隔）
     */
    fun build(
        navigate: DeviceCommand.Navigate,
        destination: AmapPlace,
        waypoints: List<AmapPlace> = emptyList(),
        start: AmapPlace? = null,
    ): String {
        val params = ArrayList<Pair<String, String>>()
        params += "sourceApplication" to SOURCE_APPLICATION
        params += "dev" to "0"
        params += "t" to navigate.mode.amapType
        if (start != null) {
            params += "slat" to start.latitude
            params += "slon" to start.longitude
            params += "sname" to start.name
        }
        params += "dlat" to destination.latitude
        params += "dlon" to destination.longitude
        params += "dname" to destination.name
        if (waypoints.isNotEmpty()) {
            params += "vian" to waypoints.size.toString()
            params += "vialons" to waypoints.joinToString("|") { it.longitude }
            params += "vialats" to waypoints.joinToString("|") { it.latitude }
            params += "vianames" to waypoints.joinToString("|") { it.name }
        }
        return "amapuri://route/plan/?" + params.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
    }

    internal fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

/** 高德 Web 服务（restapi.amap.com）地点解析：先 POI 搜索 place/text，再地址地理编码 geocode/geo。 */
class AmapNavigator(
    client: OkHttpClient = OpenAiClient.defaultClient(),
    private val baseUrl: String = "https://restapi.amap.com",
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    // 地点解析需要快速失败：整体每次请求最多 10 秒，避免界面长时间停在「正在思考…」
    private val client: OkHttpClient = client.newBuilder()
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private var cachedCityKey: String? = null
    private var cachedCity: AmapCity? = null
    private var cachedCityAt: Long = 0L

    /**
     * 获取当前所在城市（用于高德地点解析优先本地结果）：调用 /v3/ip，不等待 GPS；
     * 成功结果按 key 缓存约 30 分钟；失败返回 null（调用方退回无偏置解析）。
     */
    suspend fun currentCity(key: String): AmapCity? = withContext(Dispatchers.IO) {
        val apiKey = key.trim()
        if (apiKey.isEmpty()) return@withContext null
        val now = nowMs()
        val cached = cachedCity
        if (cachedCityKey == apiKey && cached != null && now - cachedCityAt in 0 until CITY_TTL_MS) {
            return@withContext cached
        }
        val root = runCatching {
            fetchJson("$baseUrl/v3/ip?key=${AmapUriBuilder.encode(apiKey)}")
        }.getOrNull() ?: return@withContext null
        if (root.string("status") != "1") return@withContext null
        val cityName = root.string("city")?.takeIf { it.isNotBlank() && it != "[]" }
        val provinceName = root.string("province")?.takeIf { it.isNotBlank() && it != "[]" }
        val name = cityName ?: provinceName ?: return@withContext null
        val adcode = root.string("adcode")?.takeIf { it.isNotBlank() && it != "[]" }
        val city = AmapCity(adcode = adcode, name = name)
        cachedCityKey = apiKey
        cachedCity = city
        cachedCityAt = now
        city
    }

    suspend fun geocode(key: String, name: String, city: AmapCity? = null): GeocodeResult = withContext(Dispatchers.IO) {
        val apiKey = key.trim()
        if (apiKey.isEmpty()) {
            return@withContext GeocodeResult.Failed("还没有配置高德 Web 服务 Key，请打开 设置 → 音乐与导航 填写后再试。")
        }
        val query = name.trim()
        if (query.isEmpty()) return@withContext GeocodeResult.Failed("地点名称不能为空。")

        val poi = runCatching { requestPlaceText(apiKey, query, city) }.getOrElse {
            return@withContext GeocodeResult.Failed("无法连接高德地点服务，请检查网络后重试。")
        }
        when (poi) {
            is ApiOutcome.Ok -> if (poi.place != null) return@withContext GeocodeResult.Ok(poi.place)
            is ApiOutcome.Error -> if (poi.invalidKey) return@withContext GeocodeResult.Failed(poi.message, true)
        }
        val geo = runCatching { requestGeocode(apiKey, query, city) }.getOrElse {
            return@withContext GeocodeResult.Failed("无法连接高德地点服务，请检查网络后重试。")
        }
        when (geo) {
            is ApiOutcome.Ok -> geo.place?.let { GeocodeResult.Ok(it) }
                ?: GeocodeResult.Failed("高德地图没有找到「$query」，请换个说法或加上城市名。")
            is ApiOutcome.Error -> GeocodeResult.Failed(geo.message, geo.invalidKey)
        }
    }

    private sealed interface ApiOutcome {
        data class Ok(val place: AmapPlace?) : ApiOutcome
        data class Error(val message: String, val invalidKey: Boolean = false) : ApiOutcome
    }

    private fun requestPlaceText(key: String, query: String, city: AmapCity?): ApiOutcome {
        var url = "$baseUrl/v3/place/text?key=${AmapUriBuilder.encode(key)}" +
            "&keywords=${AmapUriBuilder.encode(query)}&offset=1&page=1"
        if (city != null) {
            // city 仅优先返回该城市结果（不设 citylimit，明确说外地地名时仍可解析）
            url += "&city=${AmapUriBuilder.encode(city.queryValue)}"
        }
        val root = fetchJson(url) ?: return ApiOutcome.Error("地点解析失败，请稍后重试。")
        when (val status = root.string("status")) {
            "1" -> {
                val first = (root["pois"] as? JsonArray)?.firstOrNull() as? JsonObject
                    ?: return ApiOutcome.Ok(null)
                val location = first.string("location") ?: return ApiOutcome.Ok(null)
                val (lon, lat) = parseLocation(location) ?: return ApiOutcome.Ok(null)
                val name = first.string("name")?.takeIf { it.isNotBlank() } ?: query
                return ApiOutcome.Ok(AmapPlace(name, lon, lat))
            }
            "0" -> return errorOutcome(root.string("info"))
            else -> return ApiOutcome.Error("高德地点解析失败（状态 $status），请稍后重试。")
        }
    }

    private fun requestGeocode(key: String, query: String, city: AmapCity?): ApiOutcome {
        var url = "$baseUrl/v3/geocode/geo?key=${AmapUriBuilder.encode(key)}" +
            "&address=${AmapUriBuilder.encode(query)}"
        if (city != null) url += "&city=${AmapUriBuilder.encode(city.queryValue)}"
        val root = fetchJson(url) ?: return ApiOutcome.Error("地点解析失败，请稍后重试。")
        when (val status = root.string("status")) {
            "1" -> {
                val first = (root["geocodes"] as? JsonArray)?.firstOrNull() as? JsonObject
                    ?: return ApiOutcome.Ok(null)
                val location = first.string("location") ?: return ApiOutcome.Ok(null)
                val (lon, lat) = parseLocation(location) ?: return ApiOutcome.Ok(null)
                val name = first.string("formatted_address")?.takeIf { it.isNotBlank() } ?: query
                return ApiOutcome.Ok(AmapPlace(name, lon, lat))
            }
            "0" -> return errorOutcome(root.string("info"))
            else -> return ApiOutcome.Error("高德地点解析失败（状态 $status），请稍后重试。")
        }
    }

    private fun fetchJson(url: String): JsonObject? {
        val request = Request.Builder().url(url).header("User-Agent", "AiVoiceAssistant/1.0 (Android)").build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            return runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        }
    }

    private fun errorOutcome(info: String?): ApiOutcome.Error {
        val code = info?.trim().orEmpty()
        return when (code) {
            "INVALID_USER_KEY", "USERKEY_PLAT_NOMATCH", "INVALID_USER_SCODE", "INVALID_USER_SIGNATURE",
            "USER_KEY_RECYCLED",
            -> ApiOutcome.Error(
                "高德 Web 服务 Key 无效，请打开 设置 → 音乐与导航 重新填写（需申请「Web 服务」类型的 Key）。",
                invalidKey = true,
            )
            "DAILY_QUERY_OVER_LIMIT", "ACCESS_TOO_FREQUENT", "CUQPS_HAS_EXCEEDED_THE_LIMIT",
            "CKQPS_HAS_EXCEEDED_THE_LIMIT", "CQPS_HAS_EXCEEDED_THE_LIMIT",
            -> ApiOutcome.Error("高德地点服务请求过于频繁或已超出配额，请稍后再试。")
            else -> ApiOutcome.Error("高德地点解析失败${if (code.isNotEmpty()) "（$code）" else ""}，请稍后重试。")
        }
    }

    private fun parseLocation(location: String): Pair<String, String>? {
        val parts = location.split(',')
        if (parts.size != 2) return null
        val lon = parts[0].trim()
        val lat = parts[1].trim()
        if (lon.isEmpty() || lat.isEmpty()) return null
        if (lon.toDoubleOrNull() == null || lat.toDoubleOrNull() == null) return null
        return lon to lat
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val CITY_TTL_MS = 30 * 60 * 1000L
    }
}
