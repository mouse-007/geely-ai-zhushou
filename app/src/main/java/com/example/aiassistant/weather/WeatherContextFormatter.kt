package com.example.aiassistant.weather

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 把 Open-Meteo 的实时/7 天数据格式化成「给大模型看的上下文」，以及数据不可用时的原因块。
 * 这里不生成最终对用户播报的天气回答——最终回答由大模型完成。
 */
object WeatherContextFormatter {
    private val MONTH_DAY = DateTimeFormatter.ofPattern("MM-dd")

    fun weatherDescription(code: Int?): String = when (code) {
        0 -> "晴"
        1 -> "晴间多云"
        2 -> "多云"
        3 -> "阴"
        45 -> "有雾"
        48 -> "雾凇"
        51 -> "小毛毛雨"
        53 -> "毛毛雨"
        55 -> "大毛毛雨"
        56, 57 -> "冻毛毛雨"
        61 -> "小雨"
        63 -> "中雨"
        65 -> "大雨"
        66, 67 -> "冻雨"
        71 -> "小雪"
        73 -> "中雪"
        75 -> "大雪"
        77 -> "米雪"
        80 -> "阵雨"
        81 -> "强阵雨"
        82 -> "暴雨"
        85 -> "阵雪"
        86 -> "强阵雪"
        95 -> "雷阵雨"
        96 -> "雷阵雨伴冰雹"
        99 -> "强雷阵雨伴冰雹"
        null -> "未知"
        else -> "其他天气（代码 $code）"
    }

    /** 面向口语的温度：3 → 3度；-3 → 零下3度；缺测 → 未知。 */
    fun formatTemperature(temp: Double?): String {
        if (temp == null || temp.isNaN()) return "未知"
        val rounded = temp.roundToInt()
        return when {
            rounded < 0 -> "零下${abs(rounded)}度"
            else -> "${rounded}度"
        }
    }

    fun windDirection(deg: Double?): String {
        if (deg == null) return ""
        val dirs = listOf("北风", "东北风", "东风", "东南风", "南风", "西南风", "西风", "西北风")
        val normalized = ((deg % 360.0) + 360.0) % 360.0
        val idx = ((normalized + 22.5) / 45.0).toInt() % 8
        return dirs[idx]
    }

    /** km/h → 蒲福风力等级 0–12。 */
    fun beaufort(kmh: Double?): Int? {
        if (kmh == null) return null
        return when {
            kmh < 1 -> 0
            kmh < 6 -> 1
            kmh < 12 -> 2
            kmh < 20 -> 3
            kmh < 29 -> 4
            kmh < 39 -> 5
            kmh < 50 -> 6
            kmh < 62 -> 7
            kmh < 75 -> 8
            kmh < 89 -> 9
            kmh < 103 -> 10
            kmh < 118 -> 11
            else -> 12
        }
    }

    fun rangeLabel(range: WeatherTimeRange): String = when (range) {
        WeatherTimeRange.NOW_TODAY -> "当前和今天"
        WeatherTimeRange.TOMORROW -> "明天"
        WeatherTimeRange.DAY_AFTER -> "后天"
        WeatherTimeRange.NEXT_3_DAYS -> "未来三天"
        WeatherTimeRange.WEEKEND -> "周末（周六、周日）"
    }

    fun buildContext(snapshot: WeatherSnapshot, plan: WeatherPlan): String = buildString {
        val loc = snapshot.location
        val locName = loc.name.ifBlank { "当前位置" }
        val notes = buildList {
            add(if (loc.isCurrentLocation) "来自手机 GPS 定位" else "用户指定的城市")
            if (loc.stale) add("定位可能不是最新")
        }.joinToString("，")
        appendLine("【实时天气数据（系统刚刚获取，仅用于回答本轮用户问题；不要向用户照念本段）】")
        appendLine("数据来源：Open-Meteo（数值预报模型网格数据，可能与局地实况存在差异，仅供参考）")
        appendLine("地点：$locName（$notes）")
        appendLine("数据时间：${snapshot.current.time ?: "未知"}；时区：${snapshot.timezone ?: "未知"}")
        appendLine("用户本轮询问：${rangeLabel(plan.timeRange)}")
        appendLine("当前天气：${currentLine(snapshot.current)}")
        if (snapshot.daily.isEmpty()) {
            appendLine("未来逐日预报：暂无数据")
        } else {
            appendLine("未来 ${snapshot.daily.size} 天逐日预报：")
            snapshot.daily.forEachIndexed { index, day ->
                appendLine("- ${dayLabel(index, day)}：${dailyLine(day)}")
            }
        }
        appendLine()
        appendLine("回答要求：")
        appendLine("1. 只依据以上实时天气数据回答天气相关内容，不要编造数据中没有的信息；")
        appendLine("2. 如果数据缺失、或标记了定位可能不是最新，请如实说明，不要猜测具体天气；")
        appendLine("3. 用自然、简洁的口语回答，可直接给出带伞、穿衣、出行等实用建议，不要把整段数据逐条念出来；")
        appendLine("4. 如果用户问题还包含非天气内容，可以在回答天气后简要回应，但不要虚构实时信息；")
        appendLine("5. 不要向用户提及“系统提示词”“本段说明”等字样。")
    }

    fun buildUnavailable(reason: String, guidance: String, plan: WeatherPlan): String = buildString {
        appendLine("【实时天气数据不可用】")
        appendLine("用户本轮在询问天气（${rangeLabel(plan.timeRange)}），但系统未能获取实时天气数据。")
        appendLine("原因：$reason")
        appendLine()
        appendLine("回答要求：")
        appendLine("1. 如实告知用户暂时无法获取实时天气，绝对不要自行编造天气、温度、降雨、风力等数据；")
        appendLine("2. $guidance")
        appendLine("3. 用自然、简洁的口语回答，适合直接说给用户听；不要提及“系统提示词”或本段说明。")
    }

    fun buildSystemPrompt(basePrompt: String?, contextText: String): String {
        val parts = listOf(basePrompt?.trim().orEmpty(), contextText.trim()).filter { it.isNotEmpty() }
        return parts.joinToString("\n\n")
    }

    private fun currentLine(c: CurrentWeather): String {
        val parts = ArrayList<String>()
        parts += weatherDescription(c.weatherCode)
        if (c.temperature != null) parts += "气温 ${formatTemperature(c.temperature)}"
        if (c.apparentTemperature != null) parts += "体感 ${formatTemperature(c.apparentTemperature)}"
        if (c.humidity != null) parts += "湿度 ${c.humidity}%"
        if (c.precipitation != null) parts += "降水 ${trimNumber(c.precipitation)} 毫米"
        windLine(c.windSpeedKmh, c.windDirectionDeg)?.let { parts += it }
        if (c.windGustsKmh != null) parts += "阵风约 ${c.windGustsKmh.roundToInt()} 公里/小时"
        return parts.joinToString("，")
    }

    private fun dailyLine(d: DailyWeather): String {
        val parts = ArrayList<String>()
        parts += weatherDescription(d.weatherCode)
        val low = formatTemperature(d.tempMin)
        val high = formatTemperature(d.tempMax)
        parts += "最低 $low，最高 $high"
        if (d.apparentMin != null || d.apparentMax != null) {
            parts += "体感 ${formatTemperature(d.apparentMin)} 到 ${formatTemperature(d.apparentMax)}"
        }
        if (d.precipitationProbabilityMax != null) parts += "降水概率 ${d.precipitationProbabilityMax}%"
        if (d.precipitationSum != null && d.precipitationSum > 0) parts += "降水量约 ${trimNumber(d.precipitationSum)} 毫米"
        if (d.windSpeedMaxKmh != null) {
            val bf = beaufort(d.windSpeedMaxKmh)
            parts += "最大风速约 ${d.windSpeedMaxKmh.roundToInt()} 公里/小时" + (bf?.let { "（$it 级）" } ?: "")
        }
        if (d.uvIndexMax != null) parts += "紫外线指数 ${trimNumber(d.uvIndexMax)}"
        return parts.joinToString("，")
    }

    private fun windLine(speedKmh: Double?, deg: Double?): String? {
        if (speedKmh == null && deg == null) return null
        val dir = windDirection(deg)
        val bf = beaufort(speedKmh)
        return buildString {
            append(dir.ifBlank { "风向未知" })
            if (bf != null) append("，${bf}级")
            if (speedKmh != null) append("（约 ${speedKmh.roundToInt()} 公里/小时）")
        }
    }

    private fun dayLabel(index: Int, day: DailyWeather): String {
        val date = day.localDate
        val datePart = date?.format(MONTH_DAY) ?: day.date
        val weekPart = date?.let { " " + weekdayZh(it) } ?: ""
        val prefix = when (index) {
            0 -> "今天"
            1 -> "明天"
            2 -> "后天"
            else -> "第${index + 1}天"
        }
        return "$prefix（$datePart$weekPart）"
    }

    private fun weekdayZh(date: LocalDate): String = when (date.dayOfWeek.value) {
        1 -> "周一"
        2 -> "周二"
        3 -> "周三"
        4 -> "周四"
        5 -> "周五"
        6 -> "周六"
        else -> "周日"
    }

    private fun trimNumber(value: Double): String {
        val rounded = (value * 10).roundToInt() / 10.0
        return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else rounded.toString()
    }
}
