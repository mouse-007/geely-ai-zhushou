package com.example.aiassistant.weather

import java.time.LocalDate

enum class WeatherTimeRange { NOW_TODAY, TOMORROW, DAY_AFTER, NEXT_3_DAYS, WEEKEND }

/** 一次天气提问的解析结果。locationHint 为空表示用 GPS 当前位置（或追问时沿用上一轮地点）。 */
data class WeatherPlan(
    val timeRange: WeatherTimeRange,
    val locationHint: String?,
    val isFollowUp: Boolean,
)

data class GeoLocation(
    val name: String,
    val admin1: String? = null,
    val country: String? = null,
    val latitude: Double,
    val longitude: Double,
    val timezone: String? = null,
    /** true 表示由手机 GPS 得到，false 表示用户明确说出的城市。 */
    val isCurrentLocation: Boolean = false,
    /** GPS 结果是否可能不是最新（使用降级的 last-known 位置）。 */
    val stale: Boolean = false,
)

data class CurrentWeather(
    val time: String? = null,
    val temperature: Double? = null,
    val apparentTemperature: Double? = null,
    val humidity: Int? = null,
    val precipitation: Double? = null,
    val weatherCode: Int? = null,
    val windSpeedKmh: Double? = null,
    val windDirectionDeg: Double? = null,
    val windGustsKmh: Double? = null,
)

data class DailyWeather(
    val date: String,
    val weatherCode: Int? = null,
    val tempMax: Double? = null,
    val tempMin: Double? = null,
    val apparentMax: Double? = null,
    val apparentMin: Double? = null,
    val precipitationProbabilityMax: Int? = null,
    val precipitationSum: Double? = null,
    val windSpeedMaxKmh: Double? = null,
    val uvIndexMax: Double? = null,
) {
    val localDate: LocalDate?
        get() = runCatching { LocalDate.parse(date) }.getOrNull()
}

data class ForecastData(
    val timezone: String?,
    val current: CurrentWeather,
    val daily: List<DailyWeather>,
)

data class WeatherSnapshot(
    val location: GeoLocation,
    val timezone: String?,
    val fetchedAtMillis: Long,
    val current: CurrentWeather,
    val daily: List<DailyWeather>,
)

enum class LocationFailure {
    PERMISSION_DENIED,
    GPS_DISABLED,
    TIMEOUT,
    UNAVAILABLE,
}

sealed interface LocationResult {
    data class Success(val location: GeoLocation) : LocationResult
    data class Failure(val kind: LocationFailure, val reason: String) : LocationResult
}

sealed interface WeatherContextResult {
    val contextText: String

    /** 成功获取实时数据并格式化为可注入 system 提示词的上下文块。 */
    data class Available(override val contextText: String, val location: GeoLocation) : WeatherContextResult

    /** 数据不可用（无 GPS 权限/GPS 关闭/定位超时/城市未找到/天气接口错误）；仍交给大模型生成引导回答。 */
    data class Unavailable(override val contextText: String) : WeatherContextResult
}

enum class WeatherFailureKind { NETWORK, SERVER, PARSE }

class WeatherRequestException(
    val kind: WeatherFailureKind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
