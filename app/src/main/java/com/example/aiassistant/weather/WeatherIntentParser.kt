package com.example.aiassistant.weather

/**
 * 纯函数天气意图解析：
 * - 判断一句话是不是在问天气（结合上一轮是否天气轮次来识别「那明天呢」这类追问）
 * - 提取时间范围（当前/今天、明天、后天、未来三天、周末）
 * - 提取可能的城市名（「北京天气」「我在杭州，周末天气」）；不确定时返回 null，由调用方使用 GPS 当前位置
 */
class WeatherIntentParser {

    fun parse(rawQuery: String, previousTurnWasWeather: Boolean): WeatherPlan? {
        val normalized = normalize(rawQuery)
        if (normalized.isEmpty()) return null
        var query = normalized
        for (ex in EXCLUSIONS) query = query.replace(ex, "")
        query = query.trim()
        if (query.isEmpty()) return null

        val lower = query.lowercase()
        val hasUnambiguous = containsAny(query, UNAMBIGUOUS_WEATHER)
        val hasObject = containsAny(lower, NON_WEATHER_OBJECTS)
        val hasStrong = containsAny(query, WEATHER_STRONG)
        val hasContext = containsAny(query, CONTEXT_WORDS)
        val hasTime = containsAny(query, TIME_WORDS)
        val hasOutside = containsAny(query, OUTSIDE_WORDS)
        val hasTemperature = "温度" in query

        var isWeather = false
        if (!(hasObject && !hasUnambiguous)) {
            isWeather = hasUnambiguous || hasStrong || hasTemperature ||
                (hasContext && (hasTime || hasOutside))
        }

        var cityFollowHint: String? = null
        if (!isWeather && previousTurnWasWeather) {
            val compact = query.filter { it.isLetterOrDigit() }
            // 「那北京呢」「上海呢」——切换城市并继续问天气
            val cityReply = Regex("^(?:那|那么)?([\\u4e00-\\u9fa5]{2,8})呢[?？。!！]?$").matchEntire(query)
            if (cityReply != null) {
                val candidate = cleanCandidate(cityReply.groupValues[1])
                if (candidate != null) {
                    isWeather = true
                    cityFollowHint = candidate
                } else if (hasTime) {
                    isWeather = true
                }
            }
            // 「那明天呢」「会下雨吗」「周末怎么样」等追问
            if (!isWeather && compact.length <= 14) {
                val shape = listOf("怎么样", "如何", "多少", "会不会", "要不要", "行吗", "好吗", "呢", "吗")
                if (hasTime && containsAny(query, shape)) {
                    isWeather = true
                } else if (!hasTime && compact.length <= 10 && containsAny(query, FOLLOW_UP_HINTS)) {
                    isWeather = true
                }
            }
        }
        if (!isWeather) return null

        val timeRange = parseTimeRange(query)
        val extracted = extractLocationHint(query)
        val hint = cityFollowHint ?: extracted
        return WeatherPlan(
            timeRange = timeRange,
            locationHint = hint,
            isFollowUp = previousTurnWasWeather && hint == null,
        )
    }

    fun parseTimeRange(query: String): WeatherTimeRange {
        return when {
            containsAny(query, listOf("未来三天", "未来3天", "最近三天", "接下来三天", "这几天", "这两天", "未来几天", "接下来几天", "三天")) ->
                WeatherTimeRange.NEXT_3_DAYS
            containsAny(query, WEEKEND_WORDS) -> WeatherTimeRange.WEEKEND
            containsAny(query, listOf("明天", "明日", "明早", "明晚")) &&
                containsAny(query, listOf("今天", "今日", "现在", "目前", "今晚")) -> WeatherTimeRange.NEXT_3_DAYS
            containsAny(query, listOf("明天", "明日", "明早", "明晚")) -> WeatherTimeRange.TOMORROW
            "后天" in query -> WeatherTimeRange.DAY_AFTER
            else -> WeatherTimeRange.NOW_TODAY
        }
    }

    /** 提取城市候选；无法确定（例如「今天出门要带伞吗」）时返回 null。 */
    fun extractLocationHint(rawQuery: String): String? {
        var s = normalize(rawQuery)
        for (ex in EXCLUSIONS) s = s.replace(ex, "")
        s = stripPolitePrefixes(s)

        // 「我在杭州…」「这边是上海…」
        val inCity = Regex("(?:我现在在|我目前在|我在|人在|这边是|这里是|定位在)\\s*([\\u4e00-\\u9fa5·]{2,8}|[A-Za-z][A-Za-z .'-]{1,30})").find(s)
        if (inCity != null) {
            val cleaned = cleanCandidate(inCity.groupValues[1])
            if (cleaned != null) return cleaned
        }

        // 去掉时间词后再取天气关键词之前的片段
        var t = s
        for (tw in TIME_WORDS.sortedByDescending { it.length }) t = t.replace(tw, "")
        t = t.replace(PUNCTUATION_AND_SPACES, "")
        if (t.isEmpty()) return null

        var earliest = -1
        for (kw in CUT_KEYWORDS) {
            val idx = t.indexOf(kw)
            if (idx >= 0 && (earliest < 0 || idx < earliest)) earliest = idx
        }
        if (earliest <= 0) return null
        return cleanCandidate(t.substring(0, earliest))
    }

    private fun stripPolitePrefixes(input: String): String {
        var s = input
        var changed = true
        while (changed) {
            changed = false
            for (p in POLITE_PREFIXES) {
                if (s.startsWith(p)) {
                    s = s.removePrefix(p)
                    changed = true
                    break
                }
            }
        }
        return s
    }

    private fun cleanCandidate(raw: String): String? {
        var c = raw.trim().trim(*PUNCT_TRIM)
        if (c.isEmpty()) return null
        c = c.replace(LEADING_CONNECTORS, "").trim()
        c = c.replace(TRAILING_PARTICLES, "").trim()
        c = c.replace(LEADING_CONNECTORS, "").trim()
        c = c.replace(TRAILING_PARTICLES, "").trim()
        if (c.isEmpty()) return null
        val han = Regex("^[\\u4e00-\\u9fa5·]{2,10}$").matches(c)
        val english = Regex("^[A-Za-z][A-Za-z .'-]{1,30}$").matches(c)
        if (!han && !english) return null
        if (c in STOPWORDS) return null
        return c
    }

    private fun normalize(raw: String): String {
        var s = raw.trim()
        // 去掉常见的口语开头语气词
        s = s.replace(Regex("^(?:嗯|啊|那个|呃|哎)[，,\\s]+"), "")
        s = s.replace(WHITESPACE, " ")
        return s.trim()
    }

    companion object {
        private const val MIN_LEN = 2

        private val WHITESPACE = Regex("\\s+")
        private val PUNCTUATION_AND_SPACES = Regex("[\\s，。,.!！?？、：:；;\"'“”‘’~～]")
        private val PUNCT_TRIM = charArrayOf('，', '。', '！', '？', ',', '.', '!', '?', '、', '：', ':', '；', ';', ' ', '\t', '“', '”', '‘', '’')
        private val LEADING_CONNECTORS = Regex("^(?:我在|我现在在|需要|要不要|用不用|在|去|到|从|于|的)+")
        private val TRAILING_PARTICLES = Regex("(?:需要|要不要|用不用|会不会|可能|大概|是否|的|会|要|能|那边|这边|那里|这里|附近|呢|吗|啊|吧|呀|嘛|哦)+$")

        private val EXCLUSIONS = listOf("天气之子", "天气通", "天气女孩")

        private val WEEKEND_WORDS = listOf("周末", "周六", "周日", "星期六", "星期日", "星期天", "礼拜六", "礼拜天", "礼拜日")

        /** 明确只用于天气的词 */
        private val UNAMBIGUOUS_WEATHER = listOf(
            "天气", "气温", "下雨", "下雪", "降雨", "降雪", "雨夹雪", "雷阵雨", "带伞", "雨伞",
            "冷不冷", "热不热", "刮风", "风力", "湿度", "紫外线", "空气质量", "雾霾", "降温", "升温", "寒潮",
        )

        /** 较强天气词（仍会被「烤箱温度」等非天气对象排除） */
        private val WEATHER_STRONG = UNAMBIGUOUS_WEATHER + listOf(
            "多少度", "几度", "冷吗", "热吗", "风大", "有雨", "有雪", "晴天", "阴天", "多云",
            "暴雨", "大雨", "小雨", "中雨", "雨停", "雪停",
        )

        /** 需要时间词或「外面/出门」等上下文才触发天气的词 */
        private val CONTEXT_WORDS = listOf(
            "温度", "冷", "热", "雨", "雪", "风", "晴", "阴", "云", "雾", "霜", "露", "冰", "干燥", "潮湿", "晒",
        )

        private val NON_WEATHER_OBJECTS = listOf(
            "烤箱", "空调", "冰箱", "体温", "水温", "油温", "电脑", "手机", "cpu", "显卡", "主板",
            "服务器", "暖气", "地暖", "洗澡水", "热水器", "发烧",
        )

        private val OUTSIDE_WORDS = listOf("外面", "外边", "户外", "室外", "出门")

        private val TIME_WORDS = listOf(
            "现在", "目前", "此刻", "今天", "今日", "明天", "明日", "后天", "周末", "周六", "周日",
            "星期六", "星期日", "星期天", "礼拜六", "礼拜天", "礼拜日", "未来三天", "未来3天", "最近三天",
            "接下来三天", "这几天", "这两天", "未来几天", "接下来几天", "今晚", "明早", "明晚",
            "早上", "中午", "下午", "晚上", "白天", "夜间", "本周", "这周", "最近", "未来",
        )

        private val FOLLOW_UP_HINTS = listOf(
            "下雨", "下雪", "带伞", "冷不冷", "热不热", "冷吗", "热吗", "多少度", "几度",
            "风大", "温度", "天气", "晴", "阴", "多云", "湿度", "紫外线", "降水",
        )

        private val POLITE_PREFIXES = listOf(
            "请问一下", "麻烦问一下", "帮我查一下", "帮我查查", "帮我看看", "帮我查", "帮我",
            "查一下", "查询一下", "查查", "查询", "我想知道", "想知道", "告诉我", "问一下",
            "看一下", "看看", "请问", "你好", "您好", "麻烦", "那个", "然后",
        ).sortedByDescending { it.length }

        private val CUT_KEYWORDS = (WEATHER_STRONG + CONTEXT_WORDS + listOf("温度", "天气", "气温"))
            .distinct()
            .sortedByDescending { it.length }

        private val STOPWORDS = setOf(
            "今天", "明天", "后天", "现在", "目前", "这边", "那边", "这里", "那里", "这儿", "那儿",
            "外面", "外边", "户外", "室外", "出门", "我家", "家里", "本地", "当地", "附近", "周围",
            "我们", "你们", "他们", "大家", "我", "你", "他", "她", "它", "这", "那",
            "这几天", "这两天", "周末", "最近", "未来", "白天", "晚上", "早上", "中午", "下午", "今晚", "明早", "明晚",
            "然后", "怎么样", "如何", "什么", "多少", "请问", "一下", "帮我", "告诉", "知道", "想知道",
            "温度", "天气", "气温", "下雨", "下雪", "带伞", "冷不冷", "热不热", "风大", "风力", "湿度",
            "紫外线", "空气质量", "雾霾", "晴天", "阴天", "多云", "多少度", "几度", "冷不冷", "热不热",
        ).filter { it.length >= MIN_LEN }.toSet()

        private fun containsAny(text: String, words: List<String>): Boolean = words.any { it in text }
    }
}
