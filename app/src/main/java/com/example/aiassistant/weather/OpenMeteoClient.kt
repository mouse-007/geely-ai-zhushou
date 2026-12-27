package com.example.aiassistant.weather

import com.example.aiassistant.data.remote.OpenAiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 天气数据源抽象，便于测试时替换。 */
interface WeatherDataSource {
    /** 找不到城市返回 null；网络/服务/解析错误抛 [WeatherRequestException]。 */
    suspend fun geocode(name: String): GeoLocation?

    suspend fun forecast(latitude: Double, longitude: Double): ForecastData
}

/** Open-Meteo 免 Key 客户端：中文地理编码 + 当前/7 天预报。 */
class OpenMeteoClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val forecastEndpoint: String = "https://api.open-meteo.com/v1/forecast",
    private val geocodingEndpoint: String = "https://geocoding-api.open-meteo.com/v1/search",
) : WeatherDataSource {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    /** 找不到城市返回 null；网络/服务/解析错误抛 [WeatherRequestException]。 */
    override suspend fun geocode(name: String): GeoLocation? {
        val base = geocodingEndpoint.toHttpUrlOrNull()
            ?: throw WeatherRequestException(WeatherFailureKind.PARSE, "地理编码地址无效")
        val url = base.newBuilder()
            .addQueryParameter("name", name)
            .addQueryParameter("count", "1")
            .addQueryParameter("language", "zh")
            .addQueryParameter("format", "json")
            .build()
        val body = get(url)
        val resp = try {
            json.decodeFromString(GeocodeResponse.serializer(), body)
        } catch (e: Exception) {
            throw WeatherRequestException(WeatherFailureKind.PARSE, "地理编码结果解析失败", e)
        }
        if (resp.error == true) {
            throw WeatherRequestException(WeatherFailureKind.SERVER, resp.reason ?: "地理编码服务返回错误")
        }
        val item = resp.results?.firstOrNull() ?: return null
        val display = displayName(item.name, item.admin1)
        return GeoLocation(
            name = display,
            admin1 = item.admin1,
            country = item.country,
            latitude = item.latitude,
            longitude = item.longitude,
            timezone = item.timezone,
            isCurrentLocation = false,
            stale = false,
        )
    }

    override suspend fun forecast(latitude: Double, longitude: Double): ForecastData {
        val base = forecastEndpoint.toHttpUrlOrNull()
            ?: throw WeatherRequestException(WeatherFailureKind.PARSE, "天气接口地址无效")
        val url = base.newBuilder()
            .addQueryParameter("latitude", String.format(Locale.US, "%.4f", latitude))
            .addQueryParameter("longitude", String.format(Locale.US, "%.4f", longitude))
            .addQueryParameter("current", CURRENT_FIELDS.joinToString(","))
            .addQueryParameter("daily", DAILY_FIELDS.joinToString(","))
            .addQueryParameter("timezone", "auto")
            .addQueryParameter("forecast_days", "7")
            .addQueryParameter("temperature_unit", "celsius")
            .addQueryParameter("wind_speed_unit", "kmh")
            .addQueryParameter("precipitation_unit", "mm")
            .build()
        val body = get(url)
        val resp = try {
            json.decodeFromString(ForecastResponse.serializer(), body)
        } catch (e: Exception) {
            throw WeatherRequestException(WeatherFailureKind.PARSE, "天气数据解析失败", e)
        }
        if (resp.error == true) {
            throw WeatherRequestException(WeatherFailureKind.SERVER, resp.reason ?: "天气服务返回错误")
        }
        val cur = resp.current ?: throw WeatherRequestException(WeatherFailureKind.PARSE, "天气数据缺少当前天气字段")
        val dailyDto = resp.daily
        if (dailyDto == null || dailyDto.time.isEmpty()) {
            throw WeatherRequestException(WeatherFailureKind.PARSE, "天气数据缺少逐日预报字段")
        }
        val daily = dailyDto.time.indices.map { i ->
            DailyWeather(
                date = dailyDto.time[i],
                weatherCode = dailyDto.weatherCode.getOrNull(i),
                tempMax = dailyDto.tempMax.getOrNull(i),
                tempMin = dailyDto.tempMin.getOrNull(i),
                apparentMax = dailyDto.apparentMax.getOrNull(i),
                apparentMin = dailyDto.apparentMin.getOrNull(i),
                precipitationProbabilityMax = dailyDto.precipitationProbabilityMax.getOrNull(i),
                precipitationSum = dailyDto.precipitationSum.getOrNull(i),
                windSpeedMaxKmh = dailyDto.windMax.getOrNull(i),
                uvIndexMax = dailyDto.uvMax.getOrNull(i),
            )
        }
        val current = CurrentWeather(
            time = cur.time,
            temperature = cur.temperature,
            apparentTemperature = cur.apparentTemperature,
            humidity = cur.humidity,
            precipitation = cur.precipitation,
            weatherCode = cur.weatherCode,
            windSpeedKmh = cur.windSpeed,
            windDirectionDeg = cur.windDirection,
            windGustsKmh = cur.windGusts,
        )
        return ForecastData(timezone = resp.timezone, current = current, daily = daily)
    }

    private suspend fun get(url: HttpUrl): String = suspendCancellableCoroutine { cont ->
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", OpenAiClient.USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()
        val call = httpClient.newCall(request)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isActive) return
                if (call.isCanceled()) {
                    cont.resumeWithException(CancellationException("已取消天气请求"))
                    return
                }
                val msg = when (e) {
                    is UnknownHostException -> "无法解析天气服务器地址"
                    is SocketTimeoutException -> "天气服务响应超时"
                    is ConnectException -> "无法连接天气服务器"
                    else -> "网络错误：${e.message ?: "连接中断"}"
                }
                cont.resumeWithException(WeatherRequestException(WeatherFailureKind.NETWORK, msg, e))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { resp ->
                        if (!cont.isActive) return
                        if (!resp.isSuccessful) {
                            cont.resumeWithException(
                                WeatherRequestException(WeatherFailureKind.SERVER, "天气服务返回 HTTP ${resp.code}"),
                            )
                            return
                        }
                        val body = resp.body?.string()
                        if (body.isNullOrBlank()) {
                            cont.resumeWithException(WeatherRequestException(WeatherFailureKind.PARSE, "天气服务返回空响应"))
                            return
                        }
                        if (cont.isActive) cont.resume(body)
                    }
                } catch (e: WeatherRequestException) {
                    if (cont.isActive) cont.resumeWithException(e)
                } catch (e: Exception) {
                    if (cont.isActive) {
                        cont.resumeWithException(
                            WeatherRequestException(WeatherFailureKind.NETWORK, "读取天气数据失败：${e.message ?: "连接中断"}", e),
                        )
                    }
                }
            }
        })
    }

    private fun displayName(name: String?, admin1: String?): String {
        val n = name?.trim().orEmpty()
        val a = admin1?.trim().orEmpty()
        return when {
            n.isEmpty() -> a.ifEmpty { "未知地点" }
            a.isEmpty() || a == n || a.contains(n) || n.contains(a) -> n
            else -> "$n（$a）"
        }
    }

    @Serializable
    private data class GeocodeResponse(
        val results: List<GeocodeItem>? = null,
        val error: Boolean? = null,
        val reason: String? = null,
    )

    @Serializable
    private data class GeocodeItem(
        val name: String? = null,
        val latitude: Double,
        val longitude: Double,
        val country: String? = null,
        val admin1: String? = null,
        val timezone: String? = null,
    )

    @Serializable
    private data class ForecastResponse(
        val timezone: String? = null,
        val current: CurrentDto? = null,
        val daily: DailyDto? = null,
        val error: Boolean? = null,
        val reason: String? = null,
    )

    @Serializable
    private data class CurrentDto(
        val time: String? = null,
        @SerialName("temperature_2m") val temperature: Double? = null,
        @SerialName("relative_humidity_2m") val humidity: Int? = null,
        @SerialName("apparent_temperature") val apparentTemperature: Double? = null,
        val precipitation: Double? = null,
        @SerialName("weather_code") val weatherCode: Int? = null,
        @SerialName("wind_speed_10m") val windSpeed: Double? = null,
        @SerialName("wind_direction_10m") val windDirection: Double? = null,
        @SerialName("wind_gusts_10m") val windGusts: Double? = null,
    )

    @Serializable
    private data class DailyDto(
        val time: List<String> = emptyList(),
        @SerialName("weather_code") val weatherCode: List<Int?> = emptyList(),
        @SerialName("temperature_2m_max") val tempMax: List<Double?> = emptyList(),
        @SerialName("temperature_2m_min") val tempMin: List<Double?> = emptyList(),
        @SerialName("apparent_temperature_max") val apparentMax: List<Double?> = emptyList(),
        @SerialName("apparent_temperature_min") val apparentMin: List<Double?> = emptyList(),
        @SerialName("precipitation_probability_max") val precipitationProbabilityMax: List<Int?> = emptyList(),
        @SerialName("precipitation_sum") val precipitationSum: List<Double?> = emptyList(),
        @SerialName("wind_speed_10m_max") val windMax: List<Double?> = emptyList(),
        @SerialName("uv_index_max") val uvMax: List<Double?> = emptyList(),
    )

    companion object {
        val CURRENT_FIELDS = listOf(
            "temperature_2m",
            "relative_humidity_2m",
            "apparent_temperature",
            "is_day",
            "precipitation",
            "rain",
            "showers",
            "snowfall",
            "weather_code",
            "wind_speed_10m",
            "wind_direction_10m",
            "wind_gusts_10m",
        )

        val DAILY_FIELDS = listOf(
            "weather_code",
            "temperature_2m_max",
            "temperature_2m_min",
            "apparent_temperature_max",
            "apparent_temperature_min",
            "precipitation_probability_max",
            "precipitation_sum",
            "wind_speed_10m_max",
            "uv_index_max",
        )

        fun defaultHttpClient(): OkHttpClient = OpenAiClient.defaultClient().newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
