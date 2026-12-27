package com.example.aiassistant.device

/**
 * 本地设备指令规则（纯 Kotlin）：
 * - [looksLikeCandidate]：判断一句话是否值得进入指令解析（避免普通聊天都去调用模型）
 * - [parseSimpleControl]：明确的媒体控制词（暂停/下一首/停止播放等），本地直达不再请求模型
 * - [parseLocal]：大模型不可用时的本地回退解析（常见点歌与导航/多途经点说法）
 */
class DeviceCommandParser {

    fun looksLikeCandidate(raw: String): Boolean {
        val s = clean(raw).lowercase()
        if (s.isEmpty()) return false
        if (MUSIC_HINTS.any { it in s }) return true
        if (NAV_HINTS.any { it in s }) return true
        if (Regex("(播放|放|来|听).{0,12}(歌|音乐|曲)").containsMatchIn(s)) return true
        if (Regex("(去|到|前往).{1,20}(怎么走|路线|导航)").containsMatchIn(s)) return true
        return false
    }

    /** 明确的媒体控制命令（本地 fast-path）。 */
    fun parseSimpleControl(raw: String): DeviceCommand.MusicControl? {
        val action = controlOf(normalize(raw)) ?: return null
        return DeviceCommand.MusicControl(action)
    }

    /** 本地回退解析：控制命令 → 点歌 → 导航；识别不了返回 null（交回原聊天流程）。 */
    fun parseLocal(raw: String): DeviceCommand? {
        val t = normalize(raw)
        if (t.isEmpty()) return null
        controlOf(t)?.let { return DeviceCommand.MusicControl(it) }
        parseMusicPlay(t)?.let { return it }
        return parseNavigate(raw)
    }

    // ---------- 音乐 ----------

    private fun parseMusicPlay(t: String): DeviceCommand.MusicPlay? {
        var rest = matchMusicPrefix(t) ?: return null
        for (q in QUANTIFIERS) {
            if (rest.startsWith(q) && rest.length > q.length) {
                rest = rest.removePrefix(q)
                break
            }
        }
        rest = trimParticles(rest)
        if (rest.isEmpty() || rest in GENERIC_MUSIC) return DeviceCommand.MusicPlay(null)
        for (suf in TYPE_SUFFIXES) {
            if (rest.endsWith(suf) && rest.length > suf.length) {
                rest = rest.removeSuffix(suf)
                break
            }
        }
        rest = trimParticles(rest)
        if (rest.isEmpty() || rest in GENERIC_MUSIC) return DeviceCommand.MusicPlay(null)
        if (rest.length > 30) rest = rest.take(30)
        return DeviceCommand.MusicPlay(rest)
    }

    private fun matchMusicPrefix(t: String): String? {
        val hit = MUSIC_PREFIXES.firstOrNull { t.startsWith(it) } ?: return null
        return t.removePrefix(hit)
    }

    private fun controlOf(t: String): MusicControlAction? {
        controlWord(t)?.let { return it }
        // 允许前面带「播放/放/来/切」等动词：例如「播放下一首」「切到下一首」
        for (prefix in CONTROL_PREFIXES) {
            if (t.startsWith(prefix)) {
                controlWord(t.removePrefix(prefix))?.let { return it }
            }
        }
        return null
    }

    private fun controlWord(s: String): MusicControlAction? = when (s) {
        in PAUSE_WORDS -> MusicControlAction.PAUSE
        in RESUME_WORDS -> MusicControlAction.RESUME
        in NEXT_WORDS -> MusicControlAction.NEXT
        in PREV_WORDS -> MusicControlAction.PREVIOUS
        in STOP_WORDS -> MusicControlAction.STOP
        else -> null
    }

    private fun trimParticles(input: String): String {
        var t = input
        var changed = true
        while (changed) {
            changed = false
            for (p in LEADING_FILLERS) {
                if (t.startsWith(p) && t.length > p.length) {
                    t = t.removePrefix(p)
                    changed = true
                }
            }
            for (p in TRAILING_PARTICLES) {
                if (t.endsWith(p)) {
                    t = t.removeSuffix(p)
                    changed = true
                }
            }
        }
        return t
    }

    // ---------- 导航 ----------

    private fun parseNavigate(raw: String): DeviceCommand.Navigate? {
        var s = normalizeForNav(raw)
        if (s.isEmpty()) return null
        val mode = detectMode(s)

        var start: String? = null
        var body = s
        if (s.startsWith("从")) {
            val patterns = listOf(
                Regex("^从(.+?)(?:出发|开始|走)(?:，)?(.*)$"),
                Regex("^从(.+?)，(.+)$"),
                Regex("^从(.+?)((?:到|去|前往).*)$"),
            )
            for (re in patterns) {
                val m = re.matchEntire(s) ?: continue
                val startCandidate = cleanPlace(m.groupValues[1])
                val rest = m.groupValues[2]
                if (startCandidate != null && rest.isNotEmpty()) {
                    start = startCandidate
                    body = rest
                    break
                }
            }
        }

        // 1) 途经/经过关键词
        parseViaBody(body, hasStart = start != null)?.let { (dest, vias) ->
            return buildNavigate(dest, vias, mode, start)
        }

        // 2) 顺序型：先去A，再去B，最后到C / 去A再去B
        if (body.contains("先") || body.contains("再") || body.contains("然后") || body.contains("接着") || body.contains("最后")) {
            if (body.contains("最后")) {
                val idx = body.lastIndexOf("最后")
                val before = body.substring(0, idx)
                val after = cleanPlace(stripNavPrefixes(body.substring(idx + 2)))
                if (after != null) {
                    val vias = splitSequential(before)
                    return buildNavigate(after, vias, mode, start)
                }
            } else {
                val tokens = splitSequential(body)
                if (tokens.size >= 2) {
                    val dest = tokens.last()
                    val vias = tokens.dropLast(1)
                    return buildNavigate(dest, vias, mode, start)
                }
            }
        }

        // 3) 单一目的地
        val dest = cleanPlace(stripNavPrefixes(body)) ?: return null
        if (!hasNavTrigger(raw, body)) return null
        return buildNavigate(dest, emptyList(), mode, start)
    }

    /** 解析「A 途经/经过 B、C」或「从X途经B、C到D」形式；返回（目的地, 途经点）。 */
    private fun parseViaBody(body: String, hasStart: Boolean): Pair<String, List<String>>? {
        val viaKw = VIA_KEYWORDS.firstOrNull { it in body } ?: return null
        val idx = body.indexOf(viaKw)
        val before = body.substring(0, idx).trim('，')
        val after = body.substring(idx + viaKw.length).trim('，')
        if (after.isEmpty()) return null

        // 「途经B、C，到D」/「途经B、C到D」：after 里带终点
        val destMatch = Regex("^(.+?)(?:，)?(?:到|去|前往|终点是|终点为|终点)(.+)$").matchEntire(after)
        if (destMatch != null) {
            val vias = splitPlaces(destMatch.groupValues[1])
            val dest = cleanPlace(stripNavPrefixes(destMatch.groupValues[2]))
            if (dest != null && vias.isNotEmpty()) return dest to vias
        }

        // 「导航去D途经B、C」（before 是终点）或「从X途经B、C」（无终点，无效）
        val dest = cleanPlace(stripNavPrefixes(before))
        if (dest != null) {
            val vias = splitPlaces(after)
            if (vias.isNotEmpty()) return dest to vias
        } else if (hasStart) {
            // 「从X途经B、C」没有终点：无法成行
            return null
        }
        return null
    }

    private fun buildNavigate(
        destination: String,
        waypoints: List<String>,
        mode: TravelMode,
        start: String?,
    ): DeviceCommand.Navigate? {
        val dest = cleanPlace(destination) ?: return null
        if (dest in INVALID_DESTINATIONS) return null
        val vias = waypoints
            .mapNotNull { cleanPlace(it) }
            .filter { it != dest && it !in INVALID_DESTINATIONS }
            .distinct()
            .take(DeviceCommandJson.MAX_WAYPOINTS)
        return DeviceCommand.Navigate(
            destination = dest,
            waypoints = vias,
            mode = mode,
            start = start?.takeIf { it != dest && it !in INVALID_DESTINATIONS },
        )
    }

    private fun splitPlaces(raw: String): List<String> {
        val out = ArrayList<String>()
        val normalized = raw.replace(Regex("[、，,;；]"), "|")
        for (part in normalized.split('|')) {
            for (sub in splitByConjunction(part)) {
                val p = cleanPlace(stripNavPrefixes(sub))
                if (p != null && p !in INVALID_DESTINATIONS) out += p
            }
        }
        return out.distinct()
    }

    private fun splitByConjunction(part: String): List<String> {
        var pieces = listOf(part)
        for (kw in listOf("以及", "还有")) {
            pieces = pieces.flatMap { piece ->
                if (!piece.contains(kw)) listOf(piece) else piece.split(kw)
            }
        }
        for (kw in listOf("和", "及")) {
            val regex = Regex("(?<=.)(?<!${Regex.escape(kw)})${Regex.escape(kw)}(?=.)")
            pieces = pieces.flatMap { piece ->
                if (!piece.contains(kw)) listOf(piece)
                else {
                    val split = piece.split(regex)
                    if (split.size >= 2) split else listOf(piece)
                }
            }
        }
        return pieces.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun splitSequential(raw: String): List<String> {
        val tmp = raw.replace(Regex("先去|先到|再去|再到|然后去|然后到|然后再去|然后再到|接着去|接着到|然后|接着|再去|再到|再"), "|")
            .replace(Regex("^先|\\|先"), "|")
        return tmp.split('|', '，', ',')
            .mapNotNull { cleanPlace(stripNavPrefixes(it)) }
            .filter { it !in INVALID_DESTINATIONS }
    }

    private fun detectMode(text: String): TravelMode = when {
        listOf("步行", "走路", "步行去", "走过去").any { it in text } -> TravelMode.WALKING
        listOf("骑车", "骑行", "自行车", "电动车").any { it in text } -> TravelMode.RIDING
        listOf("公交", "地铁", "坐车", "乘车", "公共交通").any { it in text } -> TravelMode.TRANSIT
        else -> TravelMode.DRIVING
    }

    private fun hasNavTrigger(raw: String, body: String): Boolean {
        val lower = raw.trim().replace(Regex("\\s+"), "")
        if (NAV_STRONG.any { it in lower }) return true
        // 「导航去…」等前缀被剥离后，body 本身是目的地；只要原始句里有明确导航动词即可
        if (NAV_VERBS.any { it in lower }) return true
        if (lower.startsWith("从") && (lower.contains("到") || lower.contains("去") || lower.contains("前往"))) return true
        if ((lower.contains("先去") || lower.contains("先到") || lower.contains("再去") || lower.contains("最后到") || lower.contains("最后去")) &&
            (lower.contains("去") || lower.contains("到"))
        ) return true
        // 单独的「去X」「到X」：需要整体较短
        if (lower.length <= 20 && body.isNotEmpty() &&
            (lower.startsWith("去") || lower.startsWith("到") || lower.startsWith("前往"))
        ) return true
        return false
    }

    private fun stripNavPrefixes(input: String): String {
        var t = input.trim().trim('，')
        var changed = true
        while (changed) {
            changed = false
            for (p in NAV_PREFIXES) {
                if (t.startsWith(p)) {
                    t = t.removePrefix(p).trimStart('，')
                    changed = true
                }
            }
        }
        return t
    }

    private fun cleanPlace(input: String): String? {
        var t = input.trim().trim('，', '。', '！', '!', '？', '?', '、', ' ')
        t = t.removePrefix("的")
        t = t.trim('，', ' ')
        if (t.isEmpty() || t.length > 30) return null
        if (t.any { it in "？?！!。" }) return null
        if (listOf("怎么", "什么", "哪", "多少", "多远", "多久", "吗", "呢", "吧").any { it in t }) return null
        return t
    }

    // ---------- 文本归一化 ----------

    private fun clean(raw: String): String = raw.trim().replace(Regex("\\s+"), "")

    private fun normalize(raw: String): String {
        val t = clean(raw).trimEnd('。', '！', '!', '？', '?', '，', ',', '~', '～', '.', '；', ';')
        return trimParticles(stripPolite(t))
    }

    private fun normalizeForNav(raw: String): String {
        var s = clean(raw).replace(Regex("[，,。；;！!？?]"), "，").trim('，')
        s = stripPolite(s)
        var changed = true
        while (changed) {
            changed = false
            for (suf in NAV_TRAILING) {
                if (s.endsWith(suf)) {
                    s = s.removeSuffix(suf).trimEnd('，')
                    changed = true
                }
            }
        }
        return s
    }

    private fun stripPolite(input: String): String {
        var t = input
        var changed = true
        while (changed) {
            changed = false
            for (p in POLITE_PREFIXES) {
                if (t.startsWith(p) && t.length > p.length) {
                    t = t.removePrefix(p)
                    changed = true
                }
            }
        }
        return t
    }

    companion object {
        private val MUSIC_HINTS = listOf(
            "播放", "放首", "放一首", "放点", "放歌", "放音乐", "来首", "来一首", "来点", "来首歌",
            "听歌", "听首", "听一首", "听音乐", "想听", "点歌", "暂停", "下一首", "下一曲",
            "上一首", "上一曲", "切歌", "换一首", "停止播放", "关闭音乐", "继续播放", "恢复播放",
            "停止音乐", "别放了", "唱首", "唱一首",
        )
        private val NAV_HINTS = listOf(
            "导航", "路线", "途经", "途径", "经过", "顺路", "怎么走", "怎么去", "带我去", "开车去",
            "驾车去", "步行去", "骑车去", "坐公交", "坐地铁", "高德", "终点", "起点", "出发", "前往",
            "先去", "先到", "再去", "再到", "最后到", "最后去",
        )

        private val POLITE_PREFIXES = listOf(
            "麻烦你", "麻烦", "请帮我", "请", "帮我", "给我", "可以帮我", "能不能帮我", "能帮我", "你能", "你可以",
        ).sortedByDescending { it.length }

        private val PAUSE_WORDS = setOf(
            "暂停", "暂停播放", "暂停音乐", "暂停一下", "暂停歌曲", "音乐暂停", "停一下", "暂停吧", "暂停音乐播放", "暂停播放音乐",
        )
        private val RESUME_WORDS = setOf(
            "继续播放", "继续音乐", "恢复播放", "接着播放", "继续放", "接着放", "继续播放音乐", "恢复播放音乐", "继续听歌", "继续播",
        )
        private val NEXT_WORDS = setOf(
            "下一首", "下一曲", "下一首歌", "下首", "换一首", "换首歌", "换下一首", "切歌", "切一首", "切到下一首",
        )
        private val PREV_WORDS = setOf(
            "上一首", "上一曲", "上一首歌", "前一首", "换上一首", "切到上一首",
        )
        private val STOP_WORDS = setOf(
            "停止播放", "停止音乐", "关闭音乐", "关掉音乐", "别放了", "不要放了", "停止音乐播放", "退出音乐", "停止播放音乐",
        )
        private val CONTROL_PREFIXES = listOf("播放一下", "播放", "切换", "放", "来", "切").sortedByDescending { it.length }

        private val MUSIC_PREFIXES = listOf(
            "播放一下", "播放一首", "播放点", "播放", "我想听", "我要听", "想听", "要听", "我想", "我要",
            "放一首", "放首", "放点", "放一点", "放歌", "放音乐", "放",
            "来一首", "来首", "来点", "来一点", "来首歌", "来歌", "来音乐", "来",
            "听一首", "听首", "听点", "听一点", "听歌", "听音乐", "听",
            "唱一首", "唱首", "唱",
        ).distinct().sortedByDescending { it.length }

        private val QUANTIFIERS = listOf("一首", "首", "一点", "点", "一些", "些", "一下", "几首", "那首", "这首", "个", "段")

        private val LEADING_FILLERS = listOf("那", "那么", "就", "再", "帮我", "给我")
        private val TRAILING_PARTICLES = listOf(
            "吧", "呀", "啊", "嘛", "呗", "呢", "哦", "好吗", "好不好", "可以吗", "行吗", "谢谢", "听",
        ).sortedByDescending { it.length }
        private val TYPE_SUFFIXES = listOf("的歌曲", "的歌", "的音乐", "歌曲", "音乐").sortedByDescending { it.length }

        private val GENERIC_MUSIC = setOf(
            "音乐", "歌", "歌曲", "歌儿", "音乐吧", "歌吧", "随便", "随便听", "随便来", "好听的", "好听的歌",
            "好听的音乐", "点歌", "什么歌", "什么音乐", "音乐听听", "歌听听", "听听", "歌听", "音乐听",
            "一下", "一些", "首歌", "一首歌",
        )

        private val VIA_KEYWORDS = listOf("途经", "途径", "经过", "路过", "顺路去", "顺路到", "顺路")

        private val NAV_PREFIXES = listOf(
            "高德导航去", "高德导航到", "高德导航", "高德", "导航前往", "导航去", "导航到", "导航",
            "路线规划", "路线", "带我去往", "带我到", "带我去", "我要去", "我想去", "带我",
            "开车去", "驾车去", "自驾去", "步行去", "骑车去", "骑行去", "坐公交去", "坐地铁去", "打车去",
            "乘坐公交去", "乘坐地铁去", "终点是", "终点为", "终点", "前往", "去", "到",
        ).sortedByDescending { it.length }

        private val NAV_TRAILING = listOf(
            "怎么开车去", "怎么坐车去", "怎么走", "怎么去", "的路线", "路线", "导航一下", "导航",
            "吧", "一下", "啊", "谢谢",
        )

        private val NAV_STRONG = listOf("导航", "路线", "途经", "途径", "经过", "顺路", "怎么走", "带我去", "高德")
        private val NAV_VERBS = listOf("前往", "出发", "开车去", "驾车去", "步行去", "骑车去", "坐公交", "坐地铁", "终点")

        private val INVALID_DESTINATIONS = setOf(
            "哪", "哪里", "哪儿", "什么地方", "什么", "这里", "那里", "这", "那", "一下", "附近", "目的地", "终点", "起点",
        )
    }
}
