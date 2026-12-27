package com.example.aiassistant

import com.example.aiassistant.voice.tts.SentenceChunker
import com.example.aiassistant.voice.tts.SpeechTextCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceChunkerTest {
    @Test
    fun splitsOnChinesePunctuationAcrossDeltas() {
        val chunker = SentenceChunker()
        assertEquals(listOf("你好！"), chunker.feed("你好！今天天气"))
        assertEquals(listOf("今天天气怎么样？"), chunker.feed("怎么样？"))
        assertEquals(emptyList<String>(), chunker.flush())
    }

    @Test
    fun newlineActsAsBoundary() {
        val chunker = SentenceChunker()
        assertEquals(listOf("第一点", "第二点"), chunker.feed("- 第一点\n- 第二点\n"))
    }

    @Test
    fun skipsFencedCodeBlockAcrossDeltas() {
        val chunker = SentenceChunker()
        val out = ArrayList<String>()
        out += chunker.feed("看代码：\n``")
        out += chunker.feed("`kotlin\nval x = 1\nprintln(x)\n`")
        out += chunker.feed("``\n完成。")
        out += chunker.flush()
        assertEquals(listOf("看代码：", "完成。"), out)
    }

    @Test
    fun onlyCodeProducesNoSpeech() {
        val chunker = SentenceChunker()
        val out = ArrayList<String>()
        out += chunker.feed("```\nfun main() {}\n```\n")
        out += chunker.flush()
        assertTrue(out.isEmpty())
    }

    @Test
    fun unclosedCodeBlockIsDroppedAtFlush() {
        val chunker = SentenceChunker()
        assertTrue(chunker.feed("说明。\n```python\nprint(1)\n").contains("说明。"))
        assertTrue(chunker.flush().isEmpty())
    }

    @Test
    fun longTextIsSplitWithoutLosingContent() {
        val chunker = SentenceChunker(maxChars = 20)
        val text = "啊".repeat(55)
        val out = chunker.feed(text) + chunker.flush()
        assertTrue(out.isNotEmpty())
        assertTrue(out.all { it.length <= 20 })
        assertEquals(text, out.joinToString(""))
    }

    @Test
    fun prefersSoftBreakForLongSentence() {
        val chunker = SentenceChunker(maxChars = 20)
        val text = "一二三四五六七八九十，十一十二十三十四十五十六十七十八"
        val out = chunker.feed(text) + chunker.flush()
        assertTrue(out.isNotEmpty())
        assertEquals(text.replace("，", ""), out.joinToString(""))
        assertTrue(out.first().length <= 20)
    }

    @Test
    fun markdownIsCleanedBeforeSpeaking() {
        val cleaner = SpeechTextCleaner
        val s = cleaner.clean("## 标题\n\n**重点** 是 [链接](https://example.com) 和 `code`。")
        assertFalse(s.contains("#"))
        assertFalse(s.contains("**"))
        assertFalse(s.contains("https://"))
        assertTrue(s.contains("重点"))
        assertTrue(s.contains("链接"))
        assertTrue(s.contains("code"))
    }

    @Test
    fun cleanerRemovesCodeFenceTableAndUrls() {
        val raw = "说明\n```\ncode()\n```\n| a | b |\n|---|---|\n| 1 | 2 |\n访问 https://example.com 即可"
        val s = SpeechTextCleaner.clean(raw)
        assertFalse(s.contains("code()"))
        assertFalse(s.contains("|"))
        assertFalse(s.contains("https://"))
        assertTrue(s.contains("访问"))
        assertTrue(s.contains("链接"))
        assertTrue(s.contains("即可"))
    }

    @Test
    fun cleanerReturnsBlankForOnlyCodeOrSymbols() {
        assertEquals("", SpeechTextCleaner.clean("```\nfun a() {}\n```"))
        assertEquals("", SpeechTextCleaner.clean("   \n"))
        assertEquals("", SpeechTextCleaner.clean("** **"))
    }

    @Test
    fun punctuationOnlyIsNotSpoken() {
        val chunker = SentenceChunker()
        val out = chunker.feed("。。。！\n") + chunker.flush()
        assertTrue(out.isEmpty())
    }

    @Test
    fun englishSentenceLongerThanMaxIsCutAtWordBoundary() {
        val chunker = SentenceChunker(maxChars = 20)
        val text = "This is a long English sentence without Chinese punctuation at all"
        val out = chunker.feed(text) + chunker.flush()
        assertTrue(out.isNotEmpty())
        assertEquals(SpeechTextCleaner.clean(text), out.joinToString(" "))
        assertTrue(out.all { it.length <= 20 })
    }
}
