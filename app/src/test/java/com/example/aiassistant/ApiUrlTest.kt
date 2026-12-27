package com.example.aiassistant

import com.example.aiassistant.util.ApiUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiUrlTest {
    @Test
    fun normalizeBase_stripsSlashesAndEndpointSuffixes() {
        assertEquals("https://api.deepseek.com/v1", ApiUrl.normalizeBase("https://api.deepseek.com/v1/"))
        assertEquals("https://api.deepseek.com/v1", ApiUrl.normalizeBase(" https://api.deepseek.com/v1/chat/completions "))
        assertEquals("https://api.deepseek.com/v1", ApiUrl.normalizeBase("https://api.deepseek.com/v1/models"))
        assertEquals("https://api.openai.com/v1", ApiUrl.normalizeBase("api.openai.com/v1/"))
    }

    @Test
    fun chatUrl_appendsEndpointOnce() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            ApiUrl.chatCompletions("https://api.deepseek.com/v1/"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            ApiUrl.chatCompletions("https://api.deepseek.com/v1/chat/completions"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            ApiUrl.models("https://api.deepseek.com/v1/chat/completions/"),
        )
    }

    @Test
    fun localHttpAllowed_remoteHttpRejected() {
        assertNull(ApiUrl.validate("http://10.0.2.2:11434/v1"))
        assertNull(ApiUrl.validate("http://localhost:8080/v1"))
        assertNull(ApiUrl.validate("https://api.deepseek.com/v1"))
        assertNotNull(ApiUrl.validate("http://api.deepseek.com/v1"))
        assertTrue(ApiUrl.validate("http://api.deepseek.com/v1")!!.contains("HTTPS"))
    }

    @Test
    fun invalidUrlsRejected() {
        assertNotNull(ApiUrl.validate(""))
        assertNotNull(ApiUrl.validate("ftp://example.com/v1"))
        assertNotNull(ApiUrl.validate("https://"))
        assertNull("带查询串的地址不支持", ApiUrl.normalizeBase("https://example.com/v1?x=1"))
    }

    @Test
    fun missingSchemeDefaultsToHttps() {
        assertNull(ApiUrl.validate("api.deepseek.com/v1"))
        assertEquals("https://api.deepseek.com/v1", ApiUrl.normalizeBase("api.deepseek.com/v1"))
    }

    @Test
    fun openCodeGoOpenAiCompatibleBaseUrl() {
        val base = "https://opencode.ai/inference/go/openai/v1"
        assertNull(ApiUrl.validate(base))
        assertEquals("$base/chat/completions", ApiUrl.chatCompletions(base))
        assertEquals("$base/models", ApiUrl.models(base))
        assertEquals(
            "https://opencode.ai/inference/go/openai/v1/chat/completions",
            ApiUrl.chatCompletions("https://opencode.ai/inference/go/openai/v1/"),
        )
        // 只填文档首页的 Go Base URL 时自动补全 OpenAI 兼容前缀
        assertEquals(
            "https://opencode.ai/inference/go/openai/v1/chat/completions",
            ApiUrl.chatCompletions("https://opencode.ai/inference/go"),
        )
        assertEquals(
            "https://opencode.ai/inference/go/openai/v1/models",
            ApiUrl.models("https://opencode.ai/inference/go/"),
        )
    }
}
