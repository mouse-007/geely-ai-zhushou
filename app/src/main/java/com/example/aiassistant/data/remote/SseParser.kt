package com.example.aiassistant.data.remote

import kotlinx.serialization.json.Json

/**
 * 逐行解析 Server-Sent Events 的 data 负载。
 * - 兼容标准格式（data: {...} + 空行）以及省略空行的服务
 * - 支持把同一条事件拆成多行 data: 的服务
 * - 忽略注释行（以 : 开头）与其他字段
 */
class SseParser {
    private val dataLines = mutableListOf<String>()

    fun feed(rawLine: String): List<String> {
        val line = rawLine.trimEnd('\r')
        val out = mutableListOf<String>()
        when {
            line.isEmpty() -> flush(out)
            line.startsWith(":") -> Unit
            line.startsWith("data:") -> {
                val payload = line.removePrefix("data:").let { if (it.startsWith(" ")) it.substring(1) else it }
                if (payload.trim() == "[DONE]") {
                    dataLines.clear()
                    out += "[DONE]"
                } else {
                    dataLines += payload
                    // 若单行就是完整 JSON（标准 OpenAI 流），立即输出，兼容没有空行分隔的服务
                    if (dataLines.size == 1 && isCompleteJson(payload)) {
                        out += payload
                        dataLines.clear()
                    }
                }
            }
            // event: / id: / retry: 等字段忽略
            else -> Unit
        }
        return out
    }

    /** 流结束时调用，输出尚未以空行结尾的残留事件。 */
    fun finish(): List<String> {
        val out = mutableListOf<String>()
        flush(out)
        return out
    }

    private fun flush(out: MutableList<String>) {
        if (dataLines.isNotEmpty()) {
            val payload = dataLines.joinToString("\n")
            dataLines.clear()
            if (payload.isNotBlank()) out += payload
        }
    }

    private fun isCompleteJson(s: String): Boolean {
        val trimmed = s.trim()
        // 只把对象/数组视为完整 JSON；Json.parseToJsonElement 会把裸字符串也当成合法值
        if (trimmed.isEmpty() || (trimmed.first() != '{' && trimmed.first() != '[')) return false
        return try {
            Json.parseToJsonElement(trimmed)
            true
        } catch (_: Exception) {
            false
        }
    }
}
