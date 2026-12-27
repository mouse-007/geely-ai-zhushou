package com.example.aiassistant.voice.kws

import net.sourceforge.pinyin4j.PinyinHelper
import net.sourceforge.pinyin4j.format.HanyuPinyinCaseType
import net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat
import net.sourceforge.pinyin4j.format.HanyuPinyinToneType
import net.sourceforge.pinyin4j.format.HanyuPinyinVCharType

data class SyllableChoice(
    val char: String,
    val options: List<String>,
    val selectedIndex: Int = 0,
) {
    val reading: String get() = options.getOrElse(selectedIndex) { options.firstOrNull().orEmpty() }
}

data class WakeWordDraft(
    val text: String,
    val syllables: List<SyllableChoice>,
) {
    val readings: List<String> get() = syllables.map { it.reading }

    fun select(index: Int, optionIndex: Int): WakeWordDraft {
        if (index !in syllables.indices) return this
        val syl = syllables[index]
        if (optionIndex !in syl.options.indices) return this
        return copy(syllables = syllables.mapIndexed { i, s -> if (i == index) s.copy(selectedIndex = optionIndex) else s })
    }

    fun cycle(index: Int): WakeWordDraft {
        val syl = syllables.getOrNull(index) ?: return this
        if (syl.options.size <= 1) return this
        return select(index, (syl.selectedIndex + 1) % syl.options.size)
    }

    val pinyinPreview: String get() = readings.joinToString(" ")
}

sealed interface DraftResult {
    data class Ok(val draft: WakeWordDraft) : DraftResult
    data class Error(val message: String) : DraftResult
}

sealed interface TokenResult {
    data class Ok(val tokens: List<String>, val keywordLine: String) : TokenResult
    data class Error(val message: String) : TokenResult
}

/**
 * 把 2–6 个汉字转成 sherpa-onnx 中文 KWS 模型需要的 ppinyin 词元：
 * 例如「小爱同学」-> x iǎo ài t óng x ué @小爱同学。
 */
class WakeWordPhraseParser(tokens: Set<String>) {
    private val tokenSet: Set<String> = tokens

    fun buildDraft(rawText: String): DraftResult {
        val text = rawText.trim()
        if (text.length !in MIN_LENGTH..MAX_LENGTH) {
            return DraftResult.Error("唤醒词需要 $MIN_LENGTH–$MAX_LENGTH 个汉字")
        }
        val syllables = ArrayList<SyllableChoice>(text.length)
        for (ch in text) {
            if (!isHan(ch)) {
                return DraftResult.Error("唤醒词只能包含汉字，「$ch」不支持")
            }
            val options = pinyinOptions(ch)
            if (options.isEmpty()) {
                return DraftResult.Error("无法确定「$ch」的拼音，请换一个词")
            }
            syllables += SyllableChoice(char = ch.toString(), options = options)
        }
        return DraftResult.Ok(WakeWordDraft(text, syllables))
    }

    fun tokensFor(draft: WakeWordDraft): TokenResult = tokensFor(draft.text, draft.readings)

    fun tokensFor(text: String, readings: List<String>): TokenResult {
        val clean = text.trim()
        if (clean.length !in MIN_LENGTH..MAX_LENGTH) {
            return TokenResult.Error("唤醒词需要 $MIN_LENGTH–$MAX_LENGTH 个汉字")
        }
        if (readings.size != clean.length) {
            return TokenResult.Error("拼音数量与汉字数量不一致")
        }
        val all = ArrayList<String>()
        for ((i, ch) in clean.withIndex()) {
            if (!isHan(ch)) return TokenResult.Error("唤醒词只能包含汉字，「$ch」不支持")
            val reading = readings[i]
            if (reading.isBlank()) return TokenResult.Error("「$ch」缺少拼音")
            val split = splitSyllable(reading)
                ?: return TokenResult.Error("「$ch」读作「$reading」不在唤醒模型词表中，请换一个词或换一个读音")
            all += split
        }
        if (all.isEmpty()) return TokenResult.Error("无法生成唤醒词")
        val line = all.joinToString(" ") + " @" + clean
        return TokenResult.Ok(all, line)
    }

    /** 拆出一个拼音音节在 ppinyin 词表中的声母 + 韵母（或零声母整体）。 */
    fun splitSyllable(pinyin: String): List<String>? {
        if (pinyin.isBlank()) return null
        // 零声母音节（a/o/e 开头，如 ài、ér）优先整体匹配，避免被拆成 à + i 这类错误组合
        if (pinyin.first() in "aāáǎàoōóǒòeēéěèê" && pinyin in tokenSet) return listOf(pinyin)
        for (initial in listOf("zh", "ch", "sh")) {
            if (pinyin.length > initial.length && pinyin.startsWith(initial)) {
                val rest = pinyin.removePrefix(initial)
                if (initial in tokenSet && rest in tokenSet) return listOf(initial, rest)
            }
        }
        if (pinyin.length > 1) {
            val first = pinyin.substring(0, 1)
            val rest = pinyin.substring(1)
            if (first in tokenSet && rest in tokenSet) return listOf(first, rest)
        }
        if (pinyin in tokenSet) return listOf(pinyin)
        return null
    }

    private fun pinyinOptions(ch: Char): List<String> {
        val format = HanyuPinyinOutputFormat().apply {
            caseType = HanyuPinyinCaseType.LOWERCASE
            toneType = HanyuPinyinToneType.WITH_TONE_NUMBER
            vCharType = HanyuPinyinVCharType.WITH_U_AND_COLON
        }
        val readings = try {
            PinyinHelper.toHanyuPinyinStringArray(ch, format)
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        return readings.map { toneNumberToMarked(it) }
            .filter { it.isNotBlank() }
            .distinct()
    }

    companion object {
        const val MIN_LENGTH = 2
        const val MAX_LENGTH = 6

        /** 解析 sherpa-onnx tokens.txt（每行 "token id"）里的词元集合。 */
        fun parseTokenSet(tokensText: String): Set<String> {
            val set = HashSet<String>()
            for (line in tokensText.lineSequence()) {
                val t = line.trim()
                if (t.isEmpty()) continue
                set += t.substringBefore(' ')
            }
            return set
        }

        fun isHan(ch: Char): Boolean =
            ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' || ch in '\uF900'..'\uFAFF'

        /** 把 pinyin4j 的 ni3 / lv4 / nu:3 转成带声调符号的 nǐ / lǜ / nǚ。 */
        fun toneNumberToMarked(raw: String): String {
            val normalized = raw.trim().lowercase().replace("u:", "ü").replace('v', 'ü')
            if (normalized.isEmpty()) return ""
            val last = normalized.last()
            val tone = if (last in '0'..'9') last.digitToInt() else 0
            val body = if (last in '0'..'9') normalized.dropLast(1) else normalized
            if (tone !in 1..4) return body
            val idx = when {
                'a' in body -> body.indexOf('a')
                'o' in body -> body.indexOf('o')
                'e' in body -> body.indexOf('e')
                "iu" in body -> body.indexOf('u')
                "ui" in body -> body.indexOf('i')
                else -> body.indexOfLast { it == 'i' || it == 'u' || it == 'ü' }
            }
            if (idx < 0) return body
            val table = when (body[idx]) {
                'a' -> "āáǎà"
                'o' -> "ōóǒò"
                'e' -> "ēéěè"
                'i' -> "īíǐì"
                'u' -> "ūúǔù"
                'ü' -> "ǖǘǚǜ"
                else -> return body
            }
            val marked = table[tone - 1]
            return body.substring(0, idx) + marked + body.substring(idx + 1)
        }
    }
}
