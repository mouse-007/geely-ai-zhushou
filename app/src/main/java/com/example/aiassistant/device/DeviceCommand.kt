package com.example.aiassistant.device

/** 语音设备指令（仅语音助手解析执行；不进入文字聊天）。 */
sealed interface DeviceCommand {
    /** 播放音乐；[query] 为空表示泛播放（不指定歌名/歌手）。 */
    data class MusicPlay(val query: String?) : DeviceCommand

    /** 音乐播放控制（暂停/继续/上一首/下一首/停止）。 */
    data class MusicControl(val action: MusicControlAction) : DeviceCommand

    /** 高德导航路线规划（支持多途经点）。 */
    data class Navigate(
        val destination: String,
        val waypoints: List<String> = emptyList(),
        val mode: TravelMode = TravelMode.DRIVING,
        val start: String? = null,
    ) : DeviceCommand
}

enum class MusicControlAction { PAUSE, RESUME, NEXT, PREVIOUS, STOP }

enum class TravelMode(val amapType: String) {
    DRIVING("0"),
    TRANSIT("1"),
    WALKING("2"),
    RIDING("3"),
}

/** 设备指令抽取结果：Command=明确指令；NotACommand=模型判断不是指令；Unavailable=模型不可用/输出无效（需本地回退）。 */
sealed interface DeviceCommandExtraction {
    data class Command(val command: DeviceCommand) : DeviceCommandExtraction
    data object NotACommand : DeviceCommandExtraction
    data object Unavailable : DeviceCommandExtraction
}
