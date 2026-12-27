package com.example.aiassistant

import com.example.aiassistant.data.remote.ChatRequestBuilder
import com.example.aiassistant.data.remote.RequestMessage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRequestBuilderTest {
    @Test
    fun systemPromptAndPlainHistoryUseStringContent() {
        val out = ChatRequestBuilder.build(
            systemPrompt = "你是助手",
            history = listOf(
                RequestMessage("user", "你好"),
                RequestMessage("assistant", "你好，有什么可以帮你？"),
            ),
        )
        assertEquals(3, out.size)
        assertEquals("system", out[0].role)
        assertEquals(JsonPrimitive("你是助手"), out[0].content)
        assertEquals(JsonPrimitive("你好"), out[1].content)
        assertEquals(JsonPrimitive("你好，有什么可以帮你？"), out[2].content)
    }

    @Test
    fun blankSystemPromptOmitted() {
        val out = ChatRequestBuilder.build("   ", listOf(RequestMessage("user", "hi")))
        assertEquals(1, out.size)
        assertEquals("user", out[0].role)
    }

    @Test
    fun imageMessageBecomesMultimodalPartsArray() {
        val dataUrl = "data:image/jpeg;base64,AAAA"
        val out = ChatRequestBuilder.build(
            systemPrompt = null,
            history = listOf(RequestMessage("user", "这是什么？", listOf(dataUrl))),
        )
        val content = out.single().content as JsonArray
        assertEquals(2, content.size)
        val textPart = content[0].jsonObject
        assertEquals("text", textPart["type"]?.jsonPrimitive?.content)
        assertEquals("这是什么？", textPart["text"]?.jsonPrimitive?.content)
        val imagePart = content[1].jsonObject
        assertEquals("image_url", imagePart["type"]?.jsonPrimitive?.content)
        val imageUrl = imagePart["image_url"]?.jsonObject
        assertEquals(dataUrl, imageUrl?.get("url")?.jsonPrimitive?.content)
    }

    @Test
    fun imageOnlyMessageHasNoEmptyTextPart() {
        val out = ChatRequestBuilder.build(
            systemPrompt = null,
            history = listOf(RequestMessage("user", "", listOf("data:image/jpeg;base64,AAAA"))),
        )
        val content = out.single().content as JsonArray
        assertEquals(1, content.size)
        val part: JsonObject = content[0].jsonObject
        assertEquals("image_url", part["type"]?.jsonPrimitive?.content)
    }

    @Test
    fun multiImageOrderPreserved() {
        val urls = listOf("data:image/jpeg;base64,AAA", "data:image/jpeg;base64,BBB")
        val out = ChatRequestBuilder.build(null, listOf(RequestMessage("user", "对比", urls)))
        val content = out.single().content as JsonArray
        assertEquals(3, content.size)
        val second = content[2].jsonObject["image_url"]?.jsonObject?.get("url")?.jsonPrimitive?.content
        assertEquals(urls[1], second)
    }

    @Test
    fun assistantHistoryNeverCarriesImages() {
        val out = ChatRequestBuilder.build(null, listOf(RequestMessage("assistant", "文字回答")))
        assertTrue(out.single().content is JsonPrimitive)
    }
}
