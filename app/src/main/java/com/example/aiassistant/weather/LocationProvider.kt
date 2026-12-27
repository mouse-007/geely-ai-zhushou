package com.example.aiassistant.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

interface LocationProvider {
    /** 只在查询天气时调用一次：尝试获取 GPS 精确定位（可能使用短时缓存的 last-known）。 */
    suspend fun currentGpsLocation(): LocationResult
}

/**
 * 系统 GPS 定位（LocationManager.GPS_PROVIDER），不依赖 Google Play Services，不退回网络定位。
 * 仅接受 ACCESS_FINE_LOCATION（精确位置）；只有大致位置权限时返回 PERMISSION_DENIED。
 */
class AndroidGpsLocationProvider(
    context: Context,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val freshTtlMs: Long = 10 * 60 * 1000L,
    private val staleTtlMs: Long = 60 * 60 * 1000L,
    private val timeoutMs: Long = 15_000L,
    private val enableReverseGeocode: Boolean = true,
) : LocationProvider {
    private val appContext = context.applicationContext

    override suspend fun currentGpsLocation(): LocationResult = withContext(Dispatchers.IO) {
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine) {
            return@withContext LocationResult.Failure(
                LocationFailure.PERMISSION_DENIED,
                "未授予精确位置（GPS）权限",
            )
        }
        val lm = appContext.getSystemService(LocationManager::class.java)
            ?: return@withContext LocationResult.Failure(LocationFailure.UNAVAILABLE, "设备不支持定位服务")
        val gpsEnabled = runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
        if (!gpsEnabled) {
            return@withContext LocationResult.Failure(LocationFailure.GPS_DISABLED, "系统 GPS 定位未开启")
        }
        val lastKnown = runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
        val age = lastKnown?.let { (nowMs() - it.time).coerceAtLeast(0L) }

        if (lastKnown != null && age != null && age <= freshTtlMs) {
            return@withContext LocationResult.Success(toGeoLocation(lastKnown, stale = false))
        }

        val fresh = requestSingleGpsFix(lm)
        if (fresh != null) {
            return@withContext LocationResult.Success(toGeoLocation(fresh, stale = false))
        }
        if (lastKnown != null && age != null && age <= staleTtlMs) {
            return@withContext LocationResult.Success(toGeoLocation(lastKnown, stale = true))
        }
        LocationResult.Failure(LocationFailure.TIMEOUT, "GPS 定位超时或暂无可用定位")
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleGpsFix(lm: LocationManager): Location? = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { cont ->
            val handler = Handler(Looper.getMainLooper())
            var finished = false
            lateinit var listener: LocationListener

            fun cleanup() {
                runCatching { lm.removeUpdates(listener) }
                handler.removeCallbacksAndMessages(null)
            }

            listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (finished) return
                    finished = true
                    cleanup()
                    if (cont.isActive) cont.resume(location)
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) {
                    if (finished) return
                    finished = true
                    cleanup()
                    if (cont.isActive) cont.resume(null)
                }
            }

            val timeout = Runnable {
                if (finished) return@Runnable
                finished = true
                cleanup()
                if (cont.isActive) cont.resume(null)
            }

            cont.invokeOnCancellation {
                if (!finished) {
                    finished = true
                    cleanup()
                }
            }
            try {
                handler.postDelayed(timeout, timeoutMs)
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    0L,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
            } catch (_: SecurityException) {
                if (!finished) {
                    finished = true
                    cleanup()
                    if (cont.isActive) cont.resume(null)
                }
            } catch (_: Exception) {
                if (!finished) {
                    finished = true
                    cleanup()
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private suspend fun toGeoLocation(location: Location, stale: Boolean): GeoLocation {
        val name = if (enableReverseGeocode) {
            reverseGeocodeName(location.latitude, location.longitude) ?: "当前位置"
        } else {
            "当前位置"
        }
        return GeoLocation(
            name = name,
            latitude = location.latitude,
            longitude = location.longitude,
            timezone = null,
            isCurrentLocation = true,
            stale = stale,
        )
    }

    private suspend fun reverseGeocodeName(lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        return withTimeoutOrNull(1200) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val geocoder = Geocoder(appContext, Locale.SIMPLIFIED_CHINESE)
                    @Suppress("DEPRECATION")
                    val addresses = geocoder.getFromLocation(lat, lon, 1)
                    val a = addresses?.firstOrNull() ?: return@runCatching null
                    listOfNotNull(a.locality, a.subAdminArea, a.adminArea)
                        .firstOrNull { !it.isNullOrBlank() }
                }.getOrNull()
            }
        }
    }
}
