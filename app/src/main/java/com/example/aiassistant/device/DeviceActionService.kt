package com.example.aiassistant.device

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.aiassistant.domain.model.AppSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 执行语音设备指令并生成要播报的确认/引导语。
 * 外部 App 的调起放在 [DeviceActionResult.postSpeechAction]，由语音控制器在确认语播报结束后执行。
 */
class DeviceActionService(
    context: Context,
    private val musicController: MusicAppController,
    private val amapNavigator: AmapNavigator,
) {
    private val appContext = context.applicationContext

    data class DeviceActionResult(
        val speechText: String,
        val postSpeechAction: (() -> Unit)? = null,
    )

    suspend fun execute(command: DeviceCommand, settings: AppSettings): DeviceActionResult =
        when (command) {
            is DeviceCommand.MusicControl -> executeMusicControl(command.action)
            is DeviceCommand.MusicPlay -> executeMusicPlay(command.query, settings.musicAppId)
            is DeviceCommand.Navigate -> prepareNavigate(command, settings.amapWebKey)
        }

    private fun executeMusicControl(action: MusicControlAction): DeviceActionResult {
        val ok = musicController.control(action)
        if (!ok) return DeviceActionResult("暂时无法控制音乐播放，请在音乐 App 中操作。")
        val text = when (action) {
            MusicControlAction.PAUSE -> "已暂停播放"
            MusicControlAction.RESUME -> "好的，继续播放"
            MusicControlAction.NEXT -> "已切换到下一首"
            MusicControlAction.PREVIOUS -> "已切换到上一首"
            MusicControlAction.STOP -> "已停止播放"
        }
        return DeviceActionResult(text)
    }

    private fun executeMusicPlay(query: String?, musicAppId: String): DeviceActionResult {
        val q = query?.trim().orEmpty()
        val app = musicController.selectedApp(musicAppId)
            ?: return DeviceActionResult("手机上还没有安装 QQ音乐、网易云音乐或汽水音乐，请安装后在 设置 → 音乐与导航 中选择。")
        if (!musicController.isInstalled(app)) {
            return DeviceActionResult("没有找到${app.displayName}，请先安装，或在 设置 → 音乐与导航 中改选其他音乐 App。")
        }
        if (q.isEmpty()) {
            return DeviceActionResult(
                speechText = "好的，为你打开${app.displayName}",
                postSpeechAction = { musicController.openPlay(musicAppId, null) },
            )
        }
        return if (MusicDeepLink.hasSearchLink(app)) {
            DeviceActionResult(
                speechText = "好的，在${app.displayName}里为你搜索「$q」",
                postSpeechAction = { musicController.openPlay(musicAppId, q) },
            )
        } else {
            DeviceActionResult(
                speechText = "已为你打开${app.displayName}，请在 App 内搜索「$q」",
                postSpeechAction = { musicController.openPlay(musicAppId, null) },
            )
        }
    }

    private suspend fun prepareNavigate(command: DeviceCommand.Navigate, amapKey: String): DeviceActionResult {
        if (amapKey.isBlank()) {
            return DeviceActionResult("还没有配置高德 Web 服务 Key，请打开 设置 → 音乐与导航 填写后再试。")
        }
        if (!isPackageInstalled(AmapUriBuilder.AMAP_PACKAGE)) {
            return DeviceActionResult("手机上还没有安装高德地图，请先安装。")
        }
        val key = amapKey.trim()
        val waypointNames = command.waypoints.take(DeviceCommandJson.MAX_WAYPOINTS)
        val startName = command.start?.takeIf { it.isNotBlank() }
        // 优先用户当前所在城市（高德 /v3/ip，不阻塞：失败时无偏置解析）
        val currentCity = amapNavigator.currentCity(key)
        // 目的地、途经点、起点并行解析，总耗时约等于单个请求而不是逐个累加
        val names = listOf(command.destination) + waypointNames + listOfNotNull(startName)
        val results: List<GeocodeResult> = coroutineScope {
            names.map { name -> async<GeocodeResult> { amapNavigator.geocode(key, name, currentCity) } }.awaitAll()
        }
        results.forEach { r ->
            if (r is GeocodeResult.Failed) return DeviceActionResult(r.message)
        }
        val places = results.map { (it as GeocodeResult.Ok).place }
        val destination = places.first()
        val waypointPlaces = places.subList(1, 1 + waypointNames.size)
        val start: AmapPlace? = if (startName != null) places.last() else null
        val multiVia = waypointPlaces.isNotEmpty()
        val mode = if (multiVia) TravelMode.DRIVING else command.mode
        val uri = AmapUriBuilder.build(
            navigate = command.copy(mode = mode),
            destination = destination,
            waypoints = waypointPlaces,
            start = start,
        )
        val text = buildString {
            append("好的，正在打开高德地图导航到「${destination.name}」")
            if (waypointPlaces.isNotEmpty()) {
                append("，途经")
                append(waypointPlaces.joinToString("、") { "「${it.name}」" })
                if (command.mode != TravelMode.DRIVING) append("（多途经点按驾车路线规划）")
            }
        }
        return DeviceActionResult(
            speechText = text,
            postSpeechAction = {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                    .setPackage(AmapUriBuilder.AMAP_PACKAGE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { appContext.startActivity(intent) }
            },
        )
    }

    private fun isPackageInstalled(packageName: String): Boolean =
        runCatching { appContext.packageManager.getLaunchIntentForPackage(packageName) != null }.getOrDefault(false)
}
