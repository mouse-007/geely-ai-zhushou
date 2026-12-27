package com.example.aiassistant

import com.example.aiassistant.domain.model.DEFAULT_WAKE_WORD
import com.example.aiassistant.domain.model.PRESET_WAKE_WORDS
import com.example.aiassistant.voice.kws.DraftResult
import com.example.aiassistant.voice.kws.TokenResult
import com.example.aiassistant.voice.kws.WakeWordPhraseParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WakeWordPhraseParserTest {
    private lateinit var tokens: Set<String>
    private lateinit var parser: WakeWordPhraseParser

    @Before
    fun setUp() {
        val text = javaClass.classLoader!!.getResourceAsStream("kws_tokens.txt")!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        tokens = WakeWordPhraseParser.parseTokenSet(text)
        parser = WakeWordPhraseParser(tokens)
    }

    @Test
    fun tokenSet_containsExpectedPinyinTokens() {
        assertTrue(tokens.containsAll(listOf("n", "ǐ", "h", "ǎo", "x", "iǎo", "zh", "ù", "sh", "ǒu", "ài", "óng", "ué")))
        assertTrue("词表是声母/韵母词元，不应包含整音节 nǐ", "nǐ" !in tokens)
        assertTrue("也不应包含整音节 tóng", "tóng" !in tokens)
    }

    @Test
    fun defaultWakeWord_tokensAndLine() {
        val result = parser.tokensFor(DEFAULT_WAKE_WORD.text, DEFAULT_WAKE_WORD.pinyin)
        assertTrue(result is TokenResult.Ok)
        result as TokenResult.Ok
        assertEquals("n ǐ h ǎo x iǎo zh ù sh ǒu", result.tokens.joinToString(" "))
        assertEquals("n ǐ h ǎo x iǎo zh ù sh ǒu @你好小助手", result.keywordLine)
    }

    @Test
    fun xiaoAiTongXue_matchesModelExample() {
        val draft = (parser.buildDraft("小爱同学") as DraftResult.Ok).draft
        assertEquals(listOf("xiǎo", "ài", "tóng", "xué"), draft.readings)
        val result = parser.tokensFor(draft) as TokenResult.Ok
        assertEquals("x iǎo ài t óng x ué", result.tokens.joinToString(" "))
        assertEquals("x iǎo ài t óng x ué @小爱同学", result.keywordLine)
    }

    @Test
    fun xiaoZhiTongXue_tokens() {
        val draft = (parser.buildDraft("小智同学") as DraftResult.Ok).draft
        val result = parser.tokensFor(draft) as TokenResult.Ok
        assertEquals("x iǎo zh ì t óng x ué", result.tokens.joinToString(" "))
    }

    @Test
    fun kwsSelfCheckPhrase_matchesModelTestKeywords() {
        val draft = (parser.buildDraft("文森特卡索") as DraftResult.Ok).draft
        val result = parser.tokensFor(draft) as TokenResult.Ok
        assertEquals("w én s ēn t è k ǎ s uǒ", result.tokens.joinToString(" "))
    }

    @Test
    fun umlautAndTonePlacement() {
        val lv = parser.tokensFor("绿色", listOf("lǜ", "sè"))
        assertTrue(lv is TokenResult.Ok)
        assertEquals("l ǜ s è", (lv as TokenResult.Ok).tokens.joinToString(" "))

        val nv = parser.tokensFor("美女", listOf("měi", "nǚ"))
        assertTrue(nv is TokenResult.Ok)
        assertEquals("m ěi n ǚ", (nv as TokenResult.Ok).tokens.joinToString(" "))

        val nve = parser.tokensFor("女", listOf("nǚ"))
        assertTrue("单字应报长度错误", nve is TokenResult.Error)
    }

    @Test
    fun polyphonicSelection_changesReadingAndStillValidates() {
        val draft = (parser.buildDraft("很好") as DraftResult.Ok).draft
        val hao = draft.syllables[1]
        assertTrue("「好」应有多个读音", hao.options.size >= 2)
        assertEquals("hǎo", hao.reading)
        val selected = draft.select(1, hao.options.indexOf("hào"))
        assertEquals("hào", selected.syllables[1].reading)
        val tokensResult = parser.tokensFor(selected)
        assertTrue(tokensResult is TokenResult.Ok)
        assertTrue((tokensResult as TokenResult.Ok).tokens.contains("ào"))
    }

    @Test
    fun rejectsNonHanAndWrongLength() {
        assertTrue(parser.buildDraft("A助手") is DraftResult.Error)
        assertTrue(parser.buildDraft("你") is DraftResult.Error)
        assertTrue(parser.buildDraft("你好你好你好你") is DraftResult.Error)
        assertTrue(parser.buildDraft("   ") is DraftResult.Error)
    }

    @Test
    fun rejectsUnsupportedPronunciation() {
        val result = parser.tokensFor("哈哈", listOf("zzz", "hā"))
        assertTrue(result is TokenResult.Error)
        assertTrue((result as TokenResult.Error).message.contains("词表"))
    }

    @Test
    fun allPresetWakeWords_areSupportedByModel() {
        for (word in PRESET_WAKE_WORDS) {
            val result = parser.tokensFor(word.text, word.pinyin)
            assertTrue("预设唤醒词不可用：${word.text} -> $result", result is TokenResult.Ok)
        }
    }

    @Test
    fun toneNumberConversion() {
        assertEquals("nǐ", WakeWordPhraseParser.toneNumberToMarked("ni3"))
        assertEquals("hǎo", WakeWordPhraseParser.toneNumberToMarked("hao3"))
        assertEquals("lǜ", WakeWordPhraseParser.toneNumberToMarked("lv4"))
        assertEquals("nǚ", WakeWordPhraseParser.toneNumberToMarked("nu:3"))
        assertEquals("lüè", WakeWordPhraseParser.toneNumberToMarked("lu:e4"))
        assertEquals("guì", WakeWordPhraseParser.toneNumberToMarked("gui4"))
        assertEquals("jiǔ", WakeWordPhraseParser.toneNumberToMarked("jiu3"))
        assertEquals("xiǎo", WakeWordPhraseParser.toneNumberToMarked("xiao3"))
        assertEquals("yuán", WakeWordPhraseParser.toneNumberToMarked("yuan2"))
        assertEquals("ma", WakeWordPhraseParser.toneNumberToMarked("ma5"))
        assertEquals("de", WakeWordPhraseParser.toneNumberToMarked("de"))
    }

    @Test
    fun splitSyllable_greedyInitials() {
        assertEquals(listOf("zh", "ōng"), parser.splitSyllable("zhōng"))
        assertEquals(listOf("sh", "ǒu"), parser.splitSyllable("shǒu"))
        assertEquals(listOf("x", "iǎo"), parser.splitSyllable("xiǎo"))
        assertEquals(listOf("ài"), parser.splitSyllable("ài"))
        assertEquals(listOf("y", "ǒu"), parser.splitSyllable("yǒu"))
        assertEquals(listOf("w", "én"), parser.splitSyllable("wén"))
        assertNull(parser.splitSyllable("zzz"))
    }

    @Test
    fun draftFromPresetXiaoZhi_hasExpectedChoices() {
        val result = parser.buildDraft("小智")
        assertTrue(result is DraftResult.Ok)
        val draft = (result as DraftResult.Ok).draft
        assertEquals(2, draft.syllables.size)
        assertNotNull(draft.syllables[0].options.firstOrNull())
        assertEquals("小", draft.syllables[0].char)
    }
}
