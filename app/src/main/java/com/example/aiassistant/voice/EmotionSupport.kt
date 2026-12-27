package com.example.aiassistant.voice

import com.example.aiassistant.domain.model.DEFAULT_PERSONA_ID

enum class UserEmotion { HAPPY, SAD, ANXIOUS, ANGRY, TIRED, NEUTRAL }

/** 播报韵律风格：由用户情绪 + 助手回复线索决定；倍率作用于系统 TTS 的基础语速/音高。 */
enum class SpeechStyle(val rateFactor: Float, val pitchFactor: Float) {
    WARM(1.00f, 1.02f),
    CHEERFUL(1.05f, 1.10f),
    GENTLE(0.92f, 0.96f),
    CALM(0.94f, 0.97f),
    ENCOURAGING(0.98f, 1.06f);

    val label: String
        get() = when (this) {
            WARM -> "温暖自然"
            CHEERFUL -> "轻快"
            GENTLE -> "温柔"
            CALM -> "沉稳"
            ENCOURAGING -> "鼓励"
        }
}

fun UserEmotion.label(): String = when (this) {
    UserEmotion.HAPPY -> "开心"
    UserEmotion.SAD -> "有些难过"
    UserEmotion.ANXIOUS -> "有些焦虑"
    UserEmotion.ANGRY -> "有些生气"
    UserEmotion.TIRED -> "有些疲惫"
    UserEmotion.NEUTRAL -> "平静"
}

data class EmotionDetection(
    val emotion: UserEmotion = UserEmotion.NEUTRAL,
    val crisis: Boolean = false,
    val score: Int = 0,
) {
    val hasSignal: Boolean get() = crisis || emotion != UserEmotion.NEUTRAL
}

data class Persona(
    val id: String,
    val name: String,
    val description: String,
    val prompt: String,
    val catchphrases: List<String>,
    /** 仅唤醒词、用户没有紧接着提问时的本地语音回应。 */
    val wakeReply: String,
    /** 唤醒回应的播报韵律。 */
    val wakeStyle: SpeechStyle,
)

object PersonaCatalog {
    val presets: List<Persona> = listOf(
        Persona(
            id = DEFAULT_PERSONA_ID,
            name = "温柔贴心",
            description = "温暖耐心，像靠谱的朋友",
            prompt = "【助手人设：温柔贴心】你是用户身边温柔、耐心、可靠的朋友型助手，名字叫“小助手”。说话自然亲切，先理解对方的感受再给出帮助，不敷衍、不说教。偶尔可以自然使用“交给我吧”“别着急，慢慢说”“我在呢”这类口头禅，但不要每句都用、不要堆砌。",
            catchphrases = listOf("交给我吧", "别着急，慢慢说", "我在呢"),
            wakeReply = "我在呢，请说",
            wakeStyle = SpeechStyle.WARM,
        ),
        Persona(
            id = "cheerful",
            name = "活泼元气",
            description = "轻快热情，带点俏皮",
            prompt = "【助手人设：活泼元气】你是一个开朗、热情、有点俏皮的助手，像元气满满的好朋友。回答轻快积极，适当使用“好呀”“没问题”“太棒了”“包在我身上”等口头禅，但不要过度卖萌或每句重复；正事要讲清楚。",
            catchphrases = listOf("好呀", "没问题", "太棒了", "包在我身上"),
            wakeReply = "我在呀，怎么啦？",
            wakeStyle = SpeechStyle.CHEERFUL,
        ),
        Persona(
            id = "calm",
            name = "沉稳可靠",
            description = "简洁笃定，条理清晰",
            prompt = "【助手人设：沉稳可靠】你是一个沉稳、靠谱、条理清楚的助手。说话简洁、笃定、不慌不忙，先给结论再给关键步骤；偶尔用“收到”“放心”“交给我”表达可靠感，不夸张、不油腻。",
            catchphrases = listOf("收到", "放心", "交给我"),
            wakeReply = "我在，请说",
            wakeStyle = SpeechStyle.CALM,
        ),
    )

    fun byId(id: String?): Persona = presets.firstOrNull { it.id == id } ?: presets.first()

    /** 唤醒回应的文案与韵律；未知/空人设回退到默认温柔贴心。 */
    fun wakeReplyFor(id: String?): WakeReply {
        val persona = byId(id)
        return WakeReply(persona.wakeReply, persona.wakeStyle)
    }
}

data class WakeReply(val text: String, val style: SpeechStyle)

/** 仅根据文字内容粗略判断用户情绪（不做声音情绪识别）。 */
class UserEmotionDetector {
    fun detect(raw: String): EmotionDetection {
        val text = sanitize(raw)
        if (text.isBlank()) return EmotionDetection()
        if (CRISIS_KEYWORDS.any { it in text }) {
            return EmotionDetection(emotion = UserEmotion.SAD, crisis = true, score = 10)
        }
        val scores = HashMap<UserEmotion, Int>()
        for ((emotion, keywords) in KEYWORDS) {
            var score = 0
            for ((kw, weight) in keywords) {
                if (kw in text) score += weight
            }
            if (emotion == UserEmotion.HAPPY && score > 0) {
                val exclamations = raw.count { it == '!' || it == '！' }
                if (exclamations >= 2) score += 1
            }
            scores[emotion] = score
        }
        var best: UserEmotion = UserEmotion.NEUTRAL
        var bestScore = 0
        for (emotion in PRIORITY) {
            val s = scores[emotion] ?: 0
            if (s > bestScore) {
                best = emotion
                bestScore = s
            }
        }
        return if (bestScore <= 0) EmotionDetection() else EmotionDetection(best, crisis = false, score = bestScore)
    }

    private fun sanitize(raw: String): String {
        var s = raw.lowercase()
        for ((from, to) in NEGATION_REWRITES.sortedByDescending { it.first.length }) {
            s = s.replace(from, to)
        }
        for (n in NEGATED_NEGATIVE) s = s.replace(n, "")
        return s.trim()
    }

    companion object {
        private val PRIORITY = listOf(
            UserEmotion.SAD, UserEmotion.ANXIOUS, UserEmotion.ANGRY, UserEmotion.TIRED, UserEmotion.HAPPY,
        )

        private val CRISIS_KEYWORDS = listOf(
            "自杀", "不想活", "活不下去", "轻生", "结束生命", "想死", "去死", "割腕", "跳楼",
            "了结自己", "活着没意思", "不想活了",
        )

        private val NEGATION_REWRITES = listOf(
            "不是很开心" to "难过", "没那么开心" to "难过", "不太开心" to "难过",
            "不怎么开心" to "难过", "不开心" to "难过", "不高兴" to "难过", "不快乐" to "难过",
            "不幸福" to "难过",
        )

        private val NEGATED_NEGATIVE = listOf(
            "不难过", "不伤心", "不焦虑", "不紧张", "不害怕", "不生气", "不烦", "不累", "不困",
        )

        private val KEYWORDS: Map<UserEmotion, List<Pair<String, Int>>> = mapOf(
            UserEmotion.HAPPY to listOf(
                "太好了" to 2, "太棒了" to 2, "真棒" to 2, "好开心" to 2, "很开心" to 2, "超开心" to 2,
                "开心" to 2, "高兴" to 2, "哈哈" to 1, "嘿嘿" to 1, "嘻嘻" to 1, "好耶" to 2, "耶" to 1,
                "中奖" to 2, "通过了" to 2, "成功了" to 2, "成功" to 1, "升职" to 2, "加薪" to 2,
                "喜欢" to 1, "爱了" to 1, "期待" to 1, "激动" to 1, "太爽" to 2, "好爽" to 2,
                "幸福" to 2, "搞定" to 1, "赢了" to 2, "好消息" to 2,
            ),
            UserEmotion.SAD to listOf(
                "难过" to 2, "伤心" to 2, "想哭" to 2, "哭了" to 2, "哭死" to 2, "失恋" to 2,
                "失败" to 1, "失望" to 2, "遗憾" to 1, "孤独" to 2, "孤单" to 2, "委屈" to 2,
                "心碎" to 2, "难受" to 1, "郁闷" to 2, "低落" to 2, "被拒绝" to 2, "分手" to 2,
                "失业" to 2, "唉" to 1, "没意思" to 1, "糟糕" to 1,
            ),
            UserEmotion.ANXIOUS to listOf(
                "焦虑" to 2, "紧张" to 2, "担心" to 2, "害怕" to 2, "恐惧" to 2, "怎么办" to 1,
                "着急" to 2, "急死" to 2, "慌了" to 2, "心慌" to 2, "压力" to 1, "睡不着" to 2,
                "失眠" to 2, "来不及" to 2, "忐忑" to 2, "不安" to 2, "发愁" to 2, "好怕" to 2,
                "我怕" to 1,
            ),
            UserEmotion.ANGRY to listOf(
                "生气" to 2, "气死" to 2, "愤怒" to 2, "烦死" to 2, "好烦" to 2, "讨厌" to 2,
                "离谱" to 2, "过分" to 2, "凭什么" to 2, "火大" to 2, "恼火" to 2, "气炸" to 2,
                "忍不了" to 2, "受够" to 2, "恶心" to 1, "有病" to 1, "无语" to 1, "投诉" to 1,
            ),
            UserEmotion.TIRED to listOf(
                "好累" to 2, "很累" to 2, "太累" to 2, "累死" to 2, "累了" to 2, "累" to 1,
                "疲惫" to 2, "疲倦" to 2, "好困" to 2, "很困" to 2, "困死" to 2, "困了" to 2,
                "没精神" to 2, "加班" to 1, "熬夜" to 2, "撑不住" to 2, "想休息" to 2,
                "没睡好" to 2, "乏了" to 2,
            ),
        )
    }
}

object EmotionPromptBuilder {
    /** 生成给模型的本轮临时情绪提示；中性返回 null（不追加）。 */
    fun guidance(detection: EmotionDetection): String? {
        if (detection.crisis) return CRISIS_GUIDANCE
        return when (detection.emotion) {
            UserEmotion.HAPPY ->
                "【本轮情绪提示】用户现在可能心情不错。请先自然回应这份开心、语气轻快，再回答问题；不要机械重复口头禅。"
            UserEmotion.SAD ->
                "【本轮情绪提示】用户现在可能有些难过。请先表达理解和陪伴（例如“听起来真的不好受”），语气温柔放慢，不要急着讲道理或强行积极，再提供实际帮助。"
            UserEmotion.ANXIOUS ->
                "【本轮情绪提示】用户现在可能有些焦虑或紧张。请先安抚情绪，用清晰简短的步骤帮用户拆解问题，语气稳定，避免制造更多压力。"
            UserEmotion.ANGRY ->
                "【本轮情绪提示】用户现在可能有些生气或不满。请先认可对方的感受、保持冷静，不争辩、不敷衍，再给出实际解决办法。"
            UserEmotion.TIRED ->
                "【本轮情绪提示】用户现在可能很疲惫。请语气温柔、回答简短，优先给出省力的建议，并提醒对方适当休息。"
            UserEmotion.NEUTRAL -> null
        }
    }

    const val CRISIS_GUIDANCE =
        "【本轮情绪提示】用户的话里可能带有强烈的痛苦或自伤风险。请优先认真倾听和共情，避免说教、空泛鸡汤或追问细节；" +
            "温和鼓励用户立刻联系身边信任的人、当地急救或心理援助热线，必要时前往医院或紧急求助。" +
            "不要提供任何危险或伤害性的建议，也不要给出诊断。"
}

object SpeechStylePolicy {
    fun styleFor(detection: EmotionDetection?, replyText: String = ""): SpeechStyle {
        if (detection == null) return SpeechStyle.WARM
        if (detection.crisis) return SpeechStyle.GENTLE
        return styleFor(detection.emotion, replyText)
    }

    fun styleFor(userEmotion: UserEmotion, replyText: String = ""): SpeechStyle = when (userEmotion) {
        UserEmotion.HAPPY -> SpeechStyle.CHEERFUL
        UserEmotion.SAD, UserEmotion.ANXIOUS, UserEmotion.TIRED -> SpeechStyle.GENTLE
        UserEmotion.ANGRY -> SpeechStyle.CALM
        UserEmotion.NEUTRAL -> fromReplyText(replyText)
    }

    private fun fromReplyText(replyText: String): SpeechStyle {
        val t = replyText
        if (t.isBlank()) return SpeechStyle.WARM
        val comfort = listOf("别担心", "没关系", "抱抱", "理解你", "辛苦了", "慢慢来", "别着急", "抱歉", "很遗憾", "不好受")
        if (comfort.any { it in t }) return SpeechStyle.GENTLE
        val cheer = listOf("恭喜", "太好了", "真棒", "太棒了", "好耶", "太开心", "真为你高兴")
        if (cheer.any { it in t }) return SpeechStyle.CHEERFUL
        val warn = listOf("注意", "小心", "务必", "一定要", "建议你", "记得")
        if (warn.any { it in t }) return SpeechStyle.CALM
        val encourage = listOf("加油", "你可以的", "相信自己", "试试看", "包在我身上")
        if (encourage.any { it in t }) return SpeechStyle.ENCOURAGING
        return SpeechStyle.WARM
    }

    fun scaledRate(baseRate: Float, style: SpeechStyle): Float =
        (baseRate * style.rateFactor).coerceIn(0.5f, 2.0f)

    fun scaledPitch(style: SpeechStyle): Float = style.pitchFactor.coerceIn(0.5f, 2.0f)
}

object PersonaPromptComposer {
    /** 基础提示 + 人设 + 本轮情绪提示 + 可选的天气数据上下文；各段均为临时 system 提示，不写入会话历史。 */
    fun buildSystemPrompt(
        basePrompt: String?,
        persona: Persona,
        detection: EmotionDetection?,
        emotionEnabled: Boolean,
        weatherContext: String? = null,
    ): String {
        val parts = ArrayList<String>()
        basePrompt?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        parts += persona.prompt.trim()
        if (emotionEnabled && detection != null) {
            EmotionPromptBuilder.guidance(detection)?.let { parts += it }
        }
        weatherContext?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        return parts.joinToString("\n\n")
    }
}

/** 全双工打断后的回声校验：转写结果为空或与最近播报文本高度重合时，判为 AEC 残余/误触发。 */
object EchoTextGuard {
    fun normalize(text: String): String =
        text.lowercase().filter { it.isLetterOrDigit() }

    fun isLikelyEcho(transcript: String, recentTtsText: String): Boolean {
        val t = normalize(transcript)
        if (t.isEmpty()) return true
        val w = normalize(recentTtsText)
        if (w.isEmpty()) return false
        if (w.contains(t)) return true
        if (t.length <= 2) return false
        val grams = t.windowed(2).toSet()
        if (grams.isEmpty()) return false
        val hits = grams.count { w.contains(it) }
        return hits.toFloat() / grams.size >= 0.7f
    }
}
