package com.example.aiassistant.device

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class LlmDeviceCommand(
    val action: String = "",
    val query: String? = null,
    val control: String? = null,
    val destination: String? = null,
    val waypoints: List<String> = emptyList(),
    val mode: String? = null,
    val start: String? = null,
)

/** 大模型设备指令抽取：提示词 + 严格 JSON 解析（纯 Kotlin，可单测）。 */
object DeviceCommandJson {
    const val MAX_WAYPOINTS = 5

    val SYSTEM_PROMPT: String = """
你是语音助手的设备指令解析器。请判断用户这句话是否在明确要求「播放/控制音乐」或「导航」；只输出一个 JSON 对象，不要输出解释、Markdown 或代码块。
可选输出格式：
{"action":"music_play","query":"歌曲名或歌手名；泛播放音乐时为空字符串"}
{"action":"music_control","control":"pause|resume|next|previous|stop"}
{"action":"navigate","destination":"最终目的地","waypoints":["按顺序的途经点"],"mode":"driving|transit|walking|riding","start":"起点，没有则为空字符串"}
{"action":"none"}
规则：
1. 只有用户明确要求播放/控制音乐或导航时才输出对应动作；询问、闲聊、知识问答、对 App 功能的提问一律输出 {"action":"none"}。
2. 途经点保持用户说出的先后顺序，最多 $MAX_WAYPOINTS 个；最终目的地放 destination，中间经过的地点按顺序放 waypoints。
3. 用户说「先去A，再去B，最后到C」时：destination=C，waypoints=[A,B]；说「导航去C，途经A和B」时：destination=C，waypoints=[A,B]；说「从X出发」时 start=X。
4. 地点名保持用户说法，不要编造地址、坐标或城市；没有途经点/起点时分别输出空数组/空字符串。
5. 点歌时 query 保留歌名或歌手名（如「播放周杰伦的歌」→ query=周杰伦）；「播放音乐/来首歌」→ query 为空字符串。
6. 出行方式默认 driving；步行 walking；骑行 riding；公交/地铁 transit。
""".trim()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    /** 解析模型输出；格式错误/字段缺失返回 Unavailable（触发本地规则回退）。 */
    fun parse(raw: String): DeviceCommandExtraction {
        val objText = extractJsonObject(raw) ?: return DeviceCommandExtraction.Unavailable
        val dto = runCatching { json.decodeFromString<LlmDeviceCommand>(objText) }.getOrNull()
            ?: return DeviceCommandExtraction.Unavailable
        return when (dto.action.trim().lowercase()) {
            "none" -> DeviceCommandExtraction.NotACommand
            "music_play", "play_music" -> {
                val q = dto.query?.trim().orEmpty().take(40)
                DeviceCommandExtraction.Command(DeviceCommand.MusicPlay(q.ifEmpty { null }))
            }
            "music_control", "control_music" -> {
                val action = parseControl(dto.control) ?: return DeviceCommandExtraction.Unavailable
                DeviceCommandExtraction.Command(DeviceCommand.MusicControl(action))
            }
            "navigate", "navigation" -> {
                val dest = dto.destination?.trim().orEmpty()
                if (dest.isEmpty() || dest.length > 40) return DeviceCommandExtraction.Unavailable
                val via = dto.waypoints
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it != dest }
                    .distinct()
                    .take(MAX_WAYPOINTS)
                val start = dto.start?.trim()?.takeIf { it.isNotEmpty() && it != dest }
                DeviceCommandExtraction.Command(
                    DeviceCommand.Navigate(
                        destination = dest,
                        waypoints = via,
                        mode = parseMode(dto.mode),
                        start = start,
                    ),
                )
            }
            else -> DeviceCommandExtraction.Unavailable
        }
    }

    private fun parseControl(raw: String?): MusicControlAction? = when (raw?.trim()?.lowercase()) {
        "pause" -> MusicControlAction.PAUSE
        "resume", "play" -> MusicControlAction.RESUME
        "next" -> MusicControlAction.NEXT
        "previous", "prev" -> MusicControlAction.PREVIOUS
        "stop" -> MusicControlAction.STOP
        else -> null
    }

    private fun parseMode(raw: String?): TravelMode = when (raw?.trim()?.lowercase()) {
        "transit", "bus", "subway", "public" -> TravelMode.TRANSIT
        "walking", "walk" -> TravelMode.WALKING
        "riding", "bike", "bicycle", "cycling" -> TravelMode.RIDING
        else -> TravelMode.DRIVING
    }

    /** 从模型输出中取出第一个完整 JSON 对象（忽略代码块围栏、前后说明）。 */
    internal fun extractJsonObject(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }
}
