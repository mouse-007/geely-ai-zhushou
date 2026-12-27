package com.example.aiassistant

import com.example.aiassistant.domain.model.DEFAULT_PERSONA_ID
import com.example.aiassistant.voice.EchoTextGuard
import com.example.aiassistant.voice.EmotionDetection
import com.example.aiassistant.voice.EmotionPromptBuilder
import com.example.aiassistant.voice.PersonaCatalog
import com.example.aiassistant.voice.PersonaPromptComposer
import com.example.aiassistant.voice.SpeechStyle
import com.example.aiassistant.voice.SpeechStylePolicy
import com.example.aiassistant.voice.UserEmotion
import com.example.aiassistant.voice.UserEmotionDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmotionSupportTest {
    private val detector = UserEmotionDetector()

    // ---------- 情绪识别 ----------

    @Test
    fun detectsSixEmotionCategories() {
        assertEquals(UserEmotion.HAPPY, detector.detect("太好了，我通过考试了！").emotion)
        assertEquals(UserEmotion.SAD, detector.detect("今天我很难过，想哭").emotion)
        assertEquals(UserEmotion.ANXIOUS, detector.detect("明天面试，我好紧张好担心").emotion)
        assertEquals(UserEmotion.ANGRY, detector.detect("这也太过分了，气死我了").emotion)
        assertEquals(UserEmotion.TIRED, detector.detect("加班到现在，好累啊").emotion)
        assertEquals(UserEmotion.NEUTRAL, detector.detect("今天天气怎么样").emotion)
        assertEquals(UserEmotion.NEUTRAL, detector.detect("").emotion)
    }

    @Test
    fun handlesNegationSafely() {
        val notHappy = detector.detect("今天不开心")
        assertEquals(UserEmotion.SAD, notHappy.emotion)
        assertFalse(notHappy.crisis)
        // 「不难过」「不累」等否定负面词不应被误判为负面情绪
        assertEquals(UserEmotion.NEUTRAL, detector.detect("我不难过，也不累").emotion)
        assertEquals(UserEmotion.NEUTRAL, detector.detect("我不生气").emotion)
    }

    @Test
    fun punctuationBoostsHappyStrength() {
        val plain = detector.detect("好开心")
        val excited = detector.detect("好开心！！")
        assertTrue(excited.score > plain.score)
        assertEquals(UserEmotion.HAPPY, excited.emotion)
    }

    @Test
    fun crisisKeywordsFlaggedWithSafetySignal() {
        for (phrase in listOf("我不想活了", "我想自杀", "活着没意思", "我想结束生命")) {
            val d = detector.detect(phrase)
            assertTrue("应识别危机: $phrase", d.crisis)
            assertTrue(d.hasSignal)
        }
        assertFalse(detector.detect("今天有点难过").crisis)
        assertFalse(detector.detect("游戏里的角色去世了").crisis)
    }

    @Test
    fun neutralHasNoPromptGuidance() {
        val d = EmotionDetection()
        assertFalse(d.hasSignal)
        assertNull(EmotionPromptBuilder.guidance(d))
    }

    // ---------- 提示词 ----------

    @Test
    fun guidanceIsEmpatheticAndDoesNotLeakLabels() {
        for (emotion in UserEmotion.entries) {
            val d = EmotionDetection(emotion)
            val g = EmotionPromptBuilder.guidance(d)
            if (emotion == UserEmotion.NEUTRAL) continue
            assertNotNull(g)
            assertTrue(g!!.isNotBlank())
            assertTrue(g.contains("【本轮情绪提示】"))
            assertFalse("不应机械点破情绪标签", g.contains("检测到你的情绪是") || g.contains(emotion.name))
        }
        assertTrue(EmotionPromptBuilder.guidance(EmotionDetection(UserEmotion.SAD))!!.contains("理解"))
        assertTrue(EmotionPromptBuilder.guidance(EmotionDetection(UserEmotion.ANXIOUS))!!.contains("安抚"))
        assertTrue(EmotionPromptBuilder.guidance(EmotionDetection(UserEmotion.TIRED))!!.contains("温柔"))
    }

    @Test
    fun crisisGuidanceEncouragesImmediateSupportAndNoHarm() {
        val g = EmotionPromptBuilder.guidance(EmotionDetection(UserEmotion.SAD, crisis = true, score = 10))
        assertEquals(EmotionPromptBuilder.CRISIS_GUIDANCE, g)
        assertTrue(g!!.contains("信任的人"))
        assertTrue(g.contains("急救") || g.contains("心理援助"))
        assertTrue(g.contains("危险"))
    }

    @Test
    fun personaCatalogHasThreePresetsAndFallback() {
        assertEquals(3, PersonaCatalog.presets.size)
        assertEquals(DEFAULT_PERSONA_ID, PersonaCatalog.byId(null).id)
        assertEquals("warm", PersonaCatalog.byId("unknown").id)
        val ids = PersonaCatalog.presets.map { it.id }
        assertEquals(listOf("warm", "cheerful", "calm"), ids)
        for (p in PersonaCatalog.presets) {
            assertTrue(p.prompt.contains(p.name))
            assertTrue(p.catchphrases.isNotEmpty())
            for (c in p.catchphrases) assertTrue(p.prompt.contains(c))
        }
    }

    @Test
    fun wakeReplyDependsOnPersonaWithFallback() {
        val warm = PersonaCatalog.wakeReplyFor("warm")
        val cheerful = PersonaCatalog.wakeReplyFor("cheerful")
        val calm = PersonaCatalog.wakeReplyFor("calm")
        assertEquals("我在呢，请说", warm.text)
        assertEquals(SpeechStyle.WARM, warm.style)
        assertEquals("我在呀，怎么啦？", cheerful.text)
        assertEquals(SpeechStyle.CHEERFUL, cheerful.style)
        assertEquals("我在，请说", calm.text)
        assertEquals(SpeechStyle.CALM, calm.style)
        assertEquals(3, setOf(warm.text, cheerful.text, calm.text).size)
        // 未知/空/缺失人设回退到默认温柔贴心
        assertEquals(warm, PersonaCatalog.wakeReplyFor(null))
        assertEquals(warm, PersonaCatalog.wakeReplyFor(""))
        assertEquals(warm, PersonaCatalog.wakeReplyFor("unknown"))
    }

    @Test
    fun composerAppendsTempPartsInOrderWithoutDuplication() {
        val persona = PersonaCatalog.byId("warm")
        val detection = EmotionDetection(UserEmotion.SAD)
        val prompt = PersonaPromptComposer.buildSystemPrompt(
            basePrompt = "基础提示",
            persona = persona,
            detection = detection,
            emotionEnabled = true,
            weatherContext = "【天气数据】北京 晴",
        )
        val expected = listOf(
            "基础提示",
            persona.prompt,
            EmotionPromptBuilder.guidance(detection)!!,
            "【天气数据】北京 晴",
        ).joinToString("\n\n")
        assertEquals(expected, prompt)
        // 只出现一次
        assertEquals(1, prompt.split(persona.prompt).size - 1)
        assertEquals(1, prompt.split(EmotionPromptBuilder.guidance(detection)!!).size - 1)
    }

    @Test
    fun composerSkipsEmotionWhenDisabledOrNeutral() {
        val persona = PersonaCatalog.byId("calm")
        val sad = EmotionDetection(UserEmotion.SAD)
        val disabled = PersonaPromptComposer.buildSystemPrompt("基础", persona, sad, emotionEnabled = false)
        assertFalse(disabled.contains("【本轮情绪提示】"))
        assertTrue(disabled.contains(persona.prompt))
        val neutral = PersonaPromptComposer.buildSystemPrompt("基础", persona, EmotionDetection(), emotionEnabled = true)
        assertFalse(neutral.contains("【本轮情绪提示】"))
        // base 为空时不产生多余空行
        val noBase = PersonaPromptComposer.buildSystemPrompt("  ", persona, null, emotionEnabled = true)
        assertEquals(persona.prompt, noBase)
    }

    // ---------- 韵律 ----------

    @Test
    fun speechStyleFollowsUserEmotion() {
        assertEquals(SpeechStyle.CHEERFUL, SpeechStylePolicy.styleFor(UserEmotion.HAPPY))
        assertEquals(SpeechStyle.GENTLE, SpeechStylePolicy.styleFor(UserEmotion.SAD))
        assertEquals(SpeechStyle.GENTLE, SpeechStylePolicy.styleFor(UserEmotion.ANXIOUS))
        assertEquals(SpeechStyle.GENTLE, SpeechStylePolicy.styleFor(UserEmotion.TIRED))
        assertEquals(SpeechStyle.CALM, SpeechStylePolicy.styleFor(UserEmotion.ANGRY))
        assertEquals(SpeechStyle.WARM, SpeechStylePolicy.styleFor(null))
        assertEquals(SpeechStyle.WARM, SpeechStylePolicy.styleFor(UserEmotion.NEUTRAL, "今天天气晴"))
        assertEquals(SpeechStyle.GENTLE, SpeechStylePolicy.styleFor(EmotionDetection(UserEmotion.SAD, crisis = true)))
    }

    @Test
    fun neutralEmotionFallsBackToReplyTextCues() {
        assertEquals(SpeechStyle.GENTLE, SpeechStylePolicy.styleFor(UserEmotion.NEUTRAL, "别担心，慢慢来"))
        assertEquals(SpeechStyle.CHEERFUL, SpeechStylePolicy.styleFor(UserEmotion.NEUTRAL, "恭喜你拿到 offer"))
        assertEquals(SpeechStyle.CALM, SpeechStylePolicy.styleFor(UserEmotion.NEUTRAL, "出门注意安全，记得带伞"))
        assertEquals(SpeechStyle.ENCOURAGING, SpeechStylePolicy.styleFor(UserEmotion.NEUTRAL, "加油，你可以的"))
        assertEquals(SpeechStyle.WARM, SpeechStylePolicy.styleFor(UserEmotion.NEUTRAL, "这是查询结果"))
    }

    @Test
    fun prosodyFactorsAndClamping() {
        assertEquals(1.05f, SpeechStyle.CHEERFUL.rateFactor, 0.0001f)
        assertEquals(1.10f, SpeechStyle.CHEERFUL.pitchFactor, 0.0001f)
        assertEquals(0.92f, SpeechStyle.GENTLE.rateFactor, 0.0001f)
        assertEquals(0.96f, SpeechStyle.GENTLE.pitchFactor, 0.0001f)
        assertEquals(0.94f, SpeechStyle.CALM.rateFactor, 0.0001f)
        assertEquals(0.97f, SpeechStyle.CALM.pitchFactor, 0.0001f)
        assertEquals(0.98f, SpeechStyle.ENCOURAGING.rateFactor, 0.0001f)
        assertEquals(1.06f, SpeechStyle.ENCOURAGING.pitchFactor, 0.0001f)
        assertEquals(1.00f, SpeechStyle.WARM.rateFactor, 0.0001f)
        assertEquals(1.02f, SpeechStyle.WARM.pitchFactor, 0.0001f)

        assertEquals(1.05f, SpeechStylePolicy.scaledRate(1.0f, SpeechStyle.CHEERFUL), 0.0001f)
        assertEquals(2.0f, SpeechStylePolicy.scaledRate(2.0f, SpeechStyle.CHEERFUL), 0.0001f)
        assertEquals(0.5f, SpeechStylePolicy.scaledRate(0.5f, SpeechStyle.GENTLE), 0.0001f)
        assertEquals(1.10f, SpeechStylePolicy.scaledPitch(SpeechStyle.CHEERFUL), 0.0001f)
    }

    // ---------- 回声校验 ----------

    @Test
    fun echoGuardRejectsEmptyAndOverlappingText() {
        assertTrue(EchoTextGuard.isLikelyEcho("", "今天天气真不错"))
        assertTrue(EchoTextGuard.isLikelyEcho("   ", "今天天气真不错"))
        assertFalse(EchoTextGuard.isLikelyEcho("今天天气怎么样", ""))
        // 子串直接判回声
        assertTrue(EchoTextGuard.isLikelyEcho("天气真不错", "今天天气真不错"))
        assertTrue(EchoTextGuard.isLikelyEcho("好的", "好的，没问题"))
        // 高 bigram 重合（非子串）
        assertTrue(EchoTextGuard.isLikelyEcho("今天天气真不错", "今天天气很好，天气真不错呢"))
        // 正常打断内容放行
        assertFalse(EchoTextGuard.isLikelyEcho("明天北京会下雨吗", "今天天气真不错，适合出去走走"))
        assertFalse(EchoTextGuard.isLikelyEcho("帮我查一下天气", "好的，我来帮你看看今天的情况"))
        // 短文本（≤2 字）且不在窗口内放行
        assertFalse(EchoTextGuard.isLikelyEcho("嗯嗯", "今天天气真不错"))
        // 归一化忽略标点空格大小写
        assertTrue(EchoTextGuard.isLikelyEcho("Hello 世界！", "hello 世界"))
    }
}
