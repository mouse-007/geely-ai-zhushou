package com.example.aiassistant.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class ApiMessage(
    val role: String,
    val content: JsonElement,
)

/** 待发送的一条消息：图片已转换成 data URL（仅视觉模型才带图）。 */
data class RequestMessage(
    val role: String,
    val content: String,
    val imageDataUrls: List<String> = emptyList(),
)

object ChatRequestBuilder {
    fun build(systemPrompt: String?, history: List<RequestMessage>): List<ApiMessage> {
        val out = ArrayList<ApiMessage>(history.size + 1)
        if (!systemPrompt.isNullOrBlank()) {
            out += ApiMessage("system", JsonPrimitive(systemPrompt.trim()))
        }
        for (m in history) {
            if (m.imageDataUrls.isEmpty()) {
                out += ApiMessage(m.role, JsonPrimitive(m.content))
            } else {
                val parts: JsonArray = buildJsonArray {
                    if (m.content.isNotBlank()) {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", m.content)
                        })
                    }
                    for (url in m.imageDataUrls) {
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject { put("url", url) })
                        })
                    }
                }
                out += ApiMessage(m.role, parts)
            }
        }
        return out
    }
}
