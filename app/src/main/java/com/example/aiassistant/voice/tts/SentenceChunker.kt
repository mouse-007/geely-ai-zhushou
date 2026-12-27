package com.example.aiassistant.voice.tts

/**
 * 把 LLM 的流式增量文本切成可朗读的句子：
 * - 遇到中文/英文句末标点、换行或达到最大长度即输出
 * - 自动跳过 ``` 代码块与 Markdown 标记（交给 SpeechTextCleaner）
 * - 同一实例内维护代码块状态，可跨多次 feed 调用
 */
class SentenceChunker(private val maxChars: Int = 60) {
    private val speech = StringBuilder()
    private val linePrefix = StringBuilder()
    private val fenceLine = StringBuilder()
    private var atLineStart = true
    private var inFence = false
    private var fenceLineAtStart = true

    fun feed(delta: String): List<String> {
        val out = ArrayList<String>()
        for (ch in delta) {
            if (inFence) {
                handleFenceChar(ch)
                continue
            }
            if (atLineStart) {
                if (ch == '\n') {
                    linePrefix.clear()
                    speech.append('\n')
                    extractComplete(speech, out)
                    continue
                }
                linePrefix.append(ch)
                val trimmed = linePrefix.toString().trimStart()
                if (trimmed.isEmpty()) continue
                if (trimmed == "```") {
                    linePrefix.clear()
                    flushRemainder(out)
                    inFence = true
                    atLineStart = false
                    fenceLine.clear()
                    fenceLineAtStart = true
                    continue
                }
                if (FENCE.startsWith(trimmed)) continue
                // 不是代码块：把行前缀（含缩进）放入朗读缓冲区
                speech.append(linePrefix)
                linePrefix.clear()
                atLineStart = false
                extractComplete(speech, out)
                continue
            }
            if (ch == '\n') {
                speech.append('\n')
                atLineStart = true
                linePrefix.clear()
                extractComplete(speech, out)
            } else {
                speech.append(ch)
                extractComplete(speech, out)
            }
        }
        return out
    }

    /** 流结束时调用：输出残留文本并彻底重置（未闭合代码块中的内容丢弃）。 */
    fun flush(): List<String> {
        val out = ArrayList<String>()
        if (!inFence) {
            if (linePrefix.isNotEmpty() && linePrefix.toString().trimStart() !in listOf("`", "``")) {
                speech.append(linePrefix)
            }
            linePrefix.clear()
            val cleaned = emit(speech.toString(), out)
            if (!cleaned) {
                // 忽略空内容
            }
        }
        reset()
        return out
    }

    fun reset() {
        speech.clear()
        linePrefix.clear()
        fenceLine.clear()
        atLineStart = true
        inFence = false
        fenceLineAtStart = true
    }

    private fun handleFenceChar(ch: Char) {
        if (ch == '\n') {
            val t = fenceLine.toString().trimStart()
            if (t.startsWith(FENCE)) {
                inFence = false
                atLineStart = true
                linePrefix.clear()
            }
            fenceLine.clear()
            fenceLineAtStart = true
        } else {
            if (fenceLineAtStart) {
                if (ch == ' ' || ch == '\t') {
                    fenceLine.append(ch)
                    return
                }
                fenceLineAtStart = false
            }
            fenceLine.append(ch)
        }
    }

    private fun flushRemainder(out: MutableList<String>) {
        if (speech.isNotBlank()) {
            emit(speech.toString(), out)
        }
        speech.clear()
        linePrefix.clear()
    }

    private fun extractComplete(buffer: StringBuilder, out: MutableList<String>) {
        while (true) {
            var termIdx = -1
            for (i in buffer.indices) {
                if (buffer[i] in TERMINATORS) {
                    termIdx = i
                    break
                }
            }
            if (termIdx >= 0) {
                val piece = buffer.substring(0, termIdx + 1)
                buffer.delete(0, termIdx + 1)
                emit(piece, out)
                continue
            }
            if (buffer.length >= maxChars) {
                val cut = findCut(buffer)
                val piece = buffer.substring(0, cut)
                buffer.delete(0, cut)
                emit(piece, out)
                continue
            }
            break
        }
    }

    private fun findCut(buffer: StringBuilder): Int {
        val limit = minOf(maxChars, buffer.length)
        val floor = maxOf(1, limit - 20)
        for (i in limit - 1 downTo floor) {
            val c = buffer[i]
            if (c in SOFT_BREAKS) return i + 1
        }
        return maxOf(1, limit)
    }

    /** 清理并输出一段文本；返回是否真正加入了朗读队列。 */
    private fun emit(raw: String, out: MutableList<String>): Boolean {
        val cleaned = SpeechTextCleaner.clean(raw)
        if (cleaned.isBlank()) return false
        if (cleaned.none { it.isLetterOrDigit() }) return false
        out += cleaned
        return true
    }

    companion object {
        private const val FENCE = "```"
        private val TERMINATORS = charArrayOf('。', '！', '？', '!', '?', '；', ';', '\n')
        private val SOFT_BREAKS = charArrayOf('，', ',', '、', '：', ':', ' ')
    }
}
