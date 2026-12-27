package com.example.aiassistant.voice.tts

/** 把 Markdown / 代码等不适合朗读的内容清理成适合 TTS 的口语文本。 */
object SpeechTextCleaner {
    private val codeFence = Regex("```[\\s\\S]*?(```|$)")
    private val image = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val link = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val htmlTag = Regex("<[^>]+>")
    private val url = Regex("https?://\\S+")
    private val inlineCode = Regex("`([^`]*)`")
    private val tableRow = Regex("(?m)^\\s*\\|.*\\|\\s*$")
    private val horizontalRule = Regex("(?m)^\\s*([-*_])\\s*(\\1\\s*){2,}$")
    private val heading = Regex("(?m)^\\s{0,3}#{1,6}\\s*")
    private val blockquote = Regex("(?m)^\\s*>+\\s*")
    private val listMarker = Regex("(?m)^\\s*([-*+]|\\d+[.)])\\s+")
    private val emphasis = Regex("(\\*\\*|__|~~|`)")
    private val spaces = Regex("[ \\t\\x0B\\f\\r]+")
    private val newlines = Regex("\\s*\\n+\\s*")

    fun clean(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw
        s = codeFence.replace(s, " ")
        s = tableRow.replace(s, " ")
        s = horizontalRule.replace(s, " ")
        s = image.replace(s, " ")
        s = link.replace(s, "$1")
        s = htmlTag.replace(s, " ")
        s = url.replace(s, "链接")
        s = inlineCode.replace(s, "$1")
        s = heading.replace(s, "")
        s = blockquote.replace(s, "")
        s = listMarker.replace(s, "")
        s = emphasis.replace(s, "")
        s = newlines.replace(s, "，")
        s = spaces.replace(s, " ")
        s = s.trim().trim('，', ',', ' ')
        // 合并连续标点
        s = s.replace(Regex("，{2,}"), "，").replace(Regex("，([。！？；])"), "$1")
        return s
    }
}
