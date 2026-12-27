package com.example.aiassistant

import com.example.aiassistant.data.remote.SseParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SseParserTest {
    private fun parseAll(text: String): List<String> {
        val parser = SseParser()
        val out = ArrayList<String>()
        for (line in text.split("\n")) {
            out += parser.feed(line)
        }
        out += parser.finish()
        return out
    }

    @Test
    fun standardEventsWithBlankLines() {
        val sse = "data: {\"a\":1}\n\ndata: {\"b\":2}\n\ndata: [DONE]\n\n"
        assertEquals(listOf("{\"a\":1}", "{\"b\":2}", "[DONE]"), parseAll(sse))
    }

    @Test
    fun eventsWithoutBlankSeparatorAreEmittedImmediately() {
        val parser = SseParser()
        assertEquals(listOf("{\"a\":1}"), parser.feed("data: {\"a\":1}"))
        assertEquals(listOf("{\"b\":2}"), parser.feed("data: {\"b\":2}"))
        assertEquals(listOf("[DONE]"), parser.feed("data: [DONE]"))
    }

    @Test
    fun multiLineDataIsJoinedUntilBlankLine() {
        val parser = SseParser()
        assertEquals(emptyList<String>(), parser.feed("data: {\"choices\":[{\"delta\":"))
        assertEquals(emptyList<String>(), parser.feed("data: {\"content\":\"拆\"}}]}"))
        assertEquals(listOf("{\"choices\":[{\"delta\":\n{\"content\":\"拆\"}}]}"), parser.feed(""))
    }

    @Test
    fun commentsAndOtherFieldsIgnored() {
        val sse = ": keep-alive\nevent: message\nid: 1\nretry: 1000\ndata: {\"x\":1}\n\n"
        assertEquals(listOf("{\"x\":1}"), parseAll(sse))
    }

    @Test
    fun crlfLineEndingsHandled() {
        val sse = "data: {\"x\":1}\r\n\r\ndata: [DONE]\r\n\r\n"
        assertEquals(listOf("{\"x\":1}", "[DONE]"), parseAll(sse))
    }

    @Test
    fun trailingEventWithoutBlankLineFlushedAtFinish() {
        val parser = SseParser()
        assertEquals(emptyList<String>(), parser.feed("data: {\"choices\":["))
        assertEquals(emptyList<String>(), parser.feed("data: {\"delta\":{\"content\":\"好\"}}]}"))
        assertEquals(listOf("{\"choices\":[\n{\"delta\":{\"content\":\"好\"}}]}"), parser.finish())
    }

    @Test
    fun doneWithSpacesStillRecognized() {
        assertEquals(listOf("[DONE]"), parseAll("data:  [DONE]\n\n"))
    }

    @Test
    fun commentsInsideDataAreNotTreatedAsComments() {
        val out = parseAll("data: hello\n: comment\ndata: world\n\n")
        assertTrue(out.single().contains("hello"))
        assertTrue(out.single().contains("world"))
    }
}
