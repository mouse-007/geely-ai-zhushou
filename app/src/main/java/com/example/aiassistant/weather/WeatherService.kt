package com.example.aiassistant.weather

import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * 天气上下文服务（单会话、纯内存）：
 * 解析意图 → 解析地点（追问复用 / 城市地理编码 / GPS 当前位置）→ 拉取 Open-Meteo 数据 →
 * 输出给大模型用的 system 上下文。天气失败时输出「不可用 + 原因 + 引导要求」，仍由大模型组织回答。
 */
class WeatherService(
    private val locationProvider: LocationProvider,
    private val client: WeatherDataSource,
    private val parser: WeatherIntentParser = WeatherIntentParser(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val geocodeTtlMs: Long = 24 * 60 * 60 * 1000L,
    private val forecastTtlMs: Long = 10 * 60 * 1000L,
    private val maxCacheEntries: Int = 24,
) {
    private data class CacheEntry<T>(val value: T, val at: Long)

    private sealed interface ResolveResult {
        data class Ok(val location: GeoLocation) : ResolveResult
        data class LocationError(val kind: LocationFailure, val reason: String) : ResolveResult
        data class CityNotFound(val city: String) : ResolveResult
        data class WeatherError(val kind: WeatherFailureKind, val message: String) : ResolveResult
    }

    private val lock = Any()
    private var lastTurnWasWeather = false
    private var lastLocation: GeoLocation? = null
    private var epoch = 0L

    private val geocodeCache = object : LinkedHashMap<String, CacheEntry<GeoLocation>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<GeoLocation>>?): Boolean =
            size > maxCacheEntries
    }

    private val forecastCache = object : LinkedHashMap<String, CacheEntry<ForecastData>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<ForecastData>>?): Boolean =
            size > maxCacheEntries
    }

    /** 结合上一轮是否天气轮次，判断这句话是不是天气问题/追问。 */
    fun plan(query: String): WeatherPlan? = synchronized(lock) {
        parser.parse(query, lastTurnWasWeather)
    }

    /** 每条用户消息都要调用：普通轮次会清除「上一轮是天气」标记（地点缓存保留但不再被追问使用）。 */
    fun noteTurn(plan: WeatherPlan?) {
        synchronized(lock) { lastTurnWasWeather = plan != null }
    }

    /** 新会话/新对话时调用：清空天气状态与会话级缓存。 */
    fun reset() {
        synchronized(lock) {
            lastTurnWasWeather = false
            lastLocation = null
            epoch++
            geocodeCache.clear()
            forecastCache.clear()
        }
    }

    suspend fun prepareContext(plan: WeatherPlan): WeatherContextResult {
        val startEpoch = synchronized(lock) { epoch }
        val location = when (val resolved = resolveLocation(plan)) {
            is ResolveResult.Ok -> resolved.location
            is ResolveResult.LocationError -> {
                return unavailable(resolved.reason, guidanceForLocation(resolved.kind), plan)
            }
            is ResolveResult.CityNotFound -> {
                return unavailable(
                    "没有找到城市「${resolved.city}」",
                    "请告诉用户没有找到这个城市，请换一个城市名再试，例如“北京天气”。不要编造该城市的天气。",
                    plan,
                )
            }
            is ResolveResult.WeatherError -> {
                return unavailable(
                    "实时天气数据暂时不可用（${resolved.message}）",
                    "请如实告诉用户实时天气数据暂时获取失败，请检查手机网络后再试。不要自行编造天气数据。",
                    plan,
                )
            }
        }
        synchronized(lock) {
            if (epoch == startEpoch) lastLocation = location
        }
        val forecast = try {
            getForecast(location)
        } catch (e: CancellationException) {
            throw e
        } catch (e: WeatherRequestException) {
            val detail = e.message ?: "网络异常"
            return unavailable(
                "实时天气数据暂时不可用（$detail）",
                "请如实告诉用户实时天气数据暂时获取失败，请检查手机网络后再试。不要自行编造天气数据。",
                plan,
            )
        } catch (e: Exception) {
            return unavailable(
                "实时天气数据暂时不可用（${e.message ?: "未知错误"}）",
                "请如实告诉用户实时天气数据暂时获取失败，请稍后再试。不要自行编造天气数据。",
                plan,
            )
        }
        val snapshot = WeatherSnapshot(
            location = location,
            timezone = forecast.timezone ?: location.timezone,
            fetchedAtMillis = nowMs(),
            current = forecast.current,
            daily = forecast.daily,
        )
        return WeatherContextResult.Available(
            contextText = WeatherContextFormatter.buildContext(snapshot, plan),
            location = location,
        )
    }

    private suspend fun resolveLocation(plan: WeatherPlan): ResolveResult {
        if (plan.isFollowUp) {
            val previous = synchronized(lock) { lastLocation }
            if (previous != null) return ResolveResult.Ok(previous)
        }
        val hint = plan.locationHint
        if (hint != null) {
            val now = nowMs()
            val cached = synchronized(lock) {
                geocodeCache[hint]?.takeIf { now - it.at <= geocodeTtlMs }?.value
            }
            if (cached != null) return ResolveResult.Ok(cached)
            val found = try {
                client.geocode(hint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: WeatherRequestException) {
                return ResolveResult.WeatherError(e.kind, e.message ?: "地理编码请求失败")
            }
            if (found == null) return ResolveResult.CityNotFound(hint)
            synchronized(lock) { geocodeCache[hint] = CacheEntry(found, nowMs()) }
            return ResolveResult.Ok(found)
        }
        return when (val result = locationProvider.currentGpsLocation()) {
            is LocationResult.Success -> ResolveResult.Ok(result.location)
            is LocationResult.Failure -> ResolveResult.LocationError(result.kind, result.reason)
        }
    }

    private suspend fun getForecast(location: GeoLocation): ForecastData {
        val key = String.format(Locale.US, "%.2f,%.2f", location.latitude, location.longitude)
        val now = nowMs()
        synchronized(lock) {
            forecastCache[key]?.takeIf { now - it.at <= forecastTtlMs }?.let { return it.value }
        }
        val data = client.forecast(location.latitude, location.longitude)
        synchronized(lock) { forecastCache[key] = CacheEntry(data, nowMs()) }
        return data
    }

    private fun unavailable(reason: String, guidance: String, plan: WeatherPlan): WeatherContextResult.Unavailable =
        WeatherContextResult.Unavailable(
            WeatherContextFormatter.buildUnavailable(reason, guidance, plan),
        )

    private fun guidanceForLocation(kind: LocationFailure): String = when (kind) {
        LocationFailure.PERMISSION_DENIED ->
            "请告诉用户：要在当前位置查天气，需要允许“精确位置”权限。可引导用户到本应用的“设置 → 天气与位置”点“允许 GPS 定位”（或在系统设置中把位置权限改为精确位置），也可以直接告诉城市名，例如“北京天气”。"
        LocationFailure.GPS_DISABLED ->
            "请告诉用户：手机的定位服务（GPS）没有开启，请打开系统定位后再试；也可以直接告诉城市名，例如“北京天气”。"
        LocationFailure.TIMEOUT, LocationFailure.UNAVAILABLE ->
            "请告诉用户：暂时无法获取当前位置（可能室内 GPS 信号弱或定位超时），可以稍后再试、到窗边或室外、确认定位已开启，也可以直接告诉城市名，例如“北京天气”。"
    }
}
