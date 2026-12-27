package com.example.aiassistant

import com.example.aiassistant.data.config.AppConfigFile
import com.example.aiassistant.data.config.AppConfigFileCodec
import com.example.aiassistant.data.config.ConfigModel
import com.example.aiassistant.data.config.ConfigParseResult
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.ModelProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppConfigFileTest {
    private fun model(
        id: String? = null,
        name: String = "模型",
        baseUrl: String = "https://api.example.com/v1",
        apiKey: String = "sk-test",
        modelId: String = "model-x",
        supportsVision: Boolean = false,
    ) = ConfigModel(id, name, baseUrl, apiKey, modelId, supportsVision)

    private fun ok(raw: String): AppConfigFile {
        val result = AppConfigFileCodec.decode(raw)
        assertTrue("expected Ok but was $result", result is ConfigParseResult.Ok)
        return (result as ConfigParseResult.Ok).config
    }

    private fun error(raw: String): String {
        val result = AppConfigFileCodec.decode(raw)
        assertTrue("expected Error but was $result", result is ConfigParseResult.Error)
        return (result as ConfigParseResult.Error).message
    }

    // ---------- encode ----------

    @Test
    fun encodeExportsAllModelsDefaultAndAmapKey() {
        val settings = AppSettings(
            profiles = listOf(
                ModelProfile("id-1", "go", "https://opencode.ai/inference/go/openai/v1", "sk-1", "kimi-k3", supportsVision = true),
                ModelProfile("id-2", "DeepSeek", "https://api.deepseek.com/v1/", "sk-2", "deepseek-chat", supportsVision = false),
            ),
            defaultProfileId = "id-2",
            amapWebKey = "amap-key-123",
        )
        val text = AppConfigFileCodec.encode(settings)
        assertTrue(text.contains("\n"))
        assertTrue(text.contains("  \"models\": ["))
        assertTrue(text.contains("\"defaultModel\": \"DeepSeek\""))
        assertTrue(text.contains("\"amapWebKey\": \"amap-key-123\""))

        val config = ok(text)
        assertEquals(2, config.models.size)
        assertEquals(listOf("id-1", "id-2"), config.models.map { it.id })
        assertEquals(listOf("go", "DeepSeek"), config.models.map { it.name })
        assertEquals("https://api.deepseek.com/v1", config.models[1].baseUrl)
        assertEquals(listOf("sk-1", "sk-2"), config.models.map { it.apiKey })
        assertEquals(listOf("kimi-k3", "deepseek-chat"), config.models.map { it.modelId })
        assertEquals(listOf(true, false), config.models.map { it.supportsVision })
        assertEquals(1, config.defaultModelIndex)
        assertEquals("amap-key-123", config.amapWebKey)
    }

    @Test
    fun encodeUsesIdWhenDefaultNameIsAmbiguous() {
        val settings = AppSettings(
            profiles = listOf(
                ModelProfile("id-1", "同名", "https://a.example.com/v1", "k1", "m1"),
                ModelProfile("id-2", "同名", "https://b.example.com/v1", "k2", "m2"),
            ),
            defaultProfileId = "id-2",
        )
        val config = ok(AppConfigFileCodec.encode(settings))
        assertEquals(1, config.defaultModelIndex)
        assertEquals("id-2", config.models[1].id)
    }

    @Test
    fun encodeWithoutProfilesOutputsEmptyTemplate() {
        val text = AppConfigFileCodec.encode(AppSettings(amapWebKey = "amap-1"))
        assertTrue(text.contains("\"models\": []"))
        assertTrue(text.contains("\"defaultModel\": \"\""))
        assertTrue(text.contains("\"amapWebKey\": \"amap-1\""))
        assertTrue(error(text).contains("models 不能为空"))
    }

    // ---------- decode ----------

    @Test
    fun decodeParsesMultipleModelsWithDefaultsAndUnknownFields() {
        val raw = """
            {
              "extra": "ignored",
              "defaultModel": "DeepSeek",
              "models": [
                {
                  "name": "go",
                  "baseUrl": "opencode.ai/inference/go",
                  "apiKey": "sk-go",
                  "modelId": "kimi-k3",
                  "supportsVision": true,
                  "unknown": 1
                },
                {
                  "id": "custom-id",
                  "name": " DeepSeek ",
                  "baseUrl": "https://api.deepseek.com/v1/chat/completions",
                  "modelId": "deepseek-chat"
                }
              ]
            }
        """.trimIndent()
        val config = ok(raw)
        assertEquals(1, config.version)
        assertEquals(2, config.models.size)
        val first = config.models[0]
        assertNull(first.id)
        assertEquals("go", first.name)
        assertEquals("https://opencode.ai/inference/go/openai/v1", first.baseUrl)
        assertEquals("sk-go", first.apiKey)
        assertEquals("kimi-k3", first.modelId)
        assertTrue(first.supportsVision)

        val second = config.models[1]
        assertEquals("custom-id", second.id)
        assertEquals("DeepSeek", second.name)
        assertEquals("https://api.deepseek.com/v1", second.baseUrl)
        assertEquals("", second.apiKey)
        assertEquals("deepseek-chat", second.modelId)
        assertFalse(second.supportsVision)

        assertEquals(1, config.defaultModelIndex)
        assertEquals("DeepSeek", config.defaultModel.name)
        assertNull(config.amapWebKey)
    }

    @Test
    fun decodeMissingNameFallsBackToModelId() {
        val config = ok("""{"models":[{"baseUrl":"https://a.example.com/v1","modelId":"qwen-plus"}]}""")
        assertEquals("qwen-plus", config.models[0].name)
        assertEquals(0, config.defaultModelIndex)
    }

    @Test
    fun decodeDefaultModelMatchesIdBeforeName() {
        val raw = """
            {
              "defaultModel": "id-b",
              "models": [
                {"id": "id-a", "name": "同名", "baseUrl": "https://a.example.com/v1", "modelId": "m1"},
                {"id": "id-b", "name": "同名", "baseUrl": "https://b.example.com/v1", "modelId": "m2"}
              ]
            }
        """.trimIndent()
        assertEquals(1, ok(raw).defaultModelIndex)
    }

    @Test
    fun decodeMissingDefaultModelUsesFirstModel() {
        val raw = """
            {"models":[
              {"name":"A","baseUrl":"https://a.example.com/v1","modelId":"m1"},
              {"name":"B","baseUrl":"https://b.example.com/v1","modelId":"m2"}
            ]}
        """.trimIndent()
        assertEquals(0, ok(raw).defaultModelIndex)
    }

    @Test
    fun decodeBomAndWhitespaceAreTolerated() {
        val raw = "\uFEFF  \n{\"models\":[{\"name\":\"A\",\"baseUrl\":\"https://a.example.com/v1\",\"modelId\":\"m1\"}]}\n  "
        assertEquals("A", ok(raw).models[0].name)
    }

    @Test
    fun decodeAllowsHttpForLocalHostsOnly() {
        val local = ok("""{"models":[{"name":"local","baseUrl":"http://localhost:8080/v1","modelId":"llama"}]}""")
        assertEquals("http://localhost:8080/v1", local.models[0].baseUrl)
        val remote = error("""{"models":[{"name":"remote","baseUrl":"http://api.example.com/v1","modelId":"m"}]}""")
        assertTrue(remote.contains("第 1 个模型"))
        assertTrue(remote.contains("HTTPS"))
    }

    @Test
    fun decodeErrorMessagesIdentifyModelIndexAndField() {
        val invalidSecond = """
            {"models":[
              {"name":"A","baseUrl":"https://a.example.com/v1","modelId":"m1"},
              {"name":"B","baseUrl":"http://api.example.com/v1","modelId":"m2"}
            ]}
        """.trimIndent()
        val msg = error(invalidSecond)
        assertTrue(msg, msg.contains("第 2 个模型"))
        assertTrue(msg, msg.contains("HTTPS"))

        val missingModelId = error("""{"models":[{"name":"A","baseUrl":"https://a.example.com/v1"}]}""")
        assertTrue(missingModelId, missingModelId.contains("第 1 个模型"))
        assertTrue(missingModelId, missingModelId.contains("模型名不能为空"))

        val emptyUrl = error("""{"models":[{"baseUrl":"   ","modelId":"m"}]}""")
        assertTrue(emptyUrl, emptyUrl.contains("Base URL 不能为空"))

        val badNameType = error("""{"models":[{"name":123,"baseUrl":"https://a.example.com/v1","modelId":"m"}]}""")
        assertTrue(badNameType, badNameType.contains("配置名称 name 必须是字符串"))

        val badVision = error("""{"models":[{"baseUrl":"https://a.example.com/v1","modelId":"m","supportsVision":"true"}]}""")
        assertTrue(badVision, badVision.contains("supportsVision"))
    }

    @Test
    fun decodeRejectsStructuralAndVersionErrors() {
        assertTrue(error("   ").contains("为空"))
        assertTrue(error("not json").contains("不是有效的 JSON"))
        assertTrue(error("[]").contains("根节点"))
        assertTrue(error("{}").contains("缺少 models"))
        assertTrue(error("""{"models":[]}""").contains("models 不能为空"))
        assertTrue(error("""{"models":{}}""").contains("models 必须是数组"))
        assertTrue(error("""{"models":[1]}""").contains("第 1 个模型"))
        assertTrue(error("""{"version":2,"models":[{"baseUrl":"https://a.example.com/v1","modelId":"m"}]}""").contains("高于当前支持的版本"))
        assertTrue(error("""{"version":"1","models":[{"baseUrl":"https://a.example.com/v1","modelId":"m"}]}""").contains("version 必须是整数"))
        assertTrue(error("""{"version":0,"models":[{"baseUrl":"https://a.example.com/v1","modelId":"m"}]}""").contains("大于等于 1"))
        assertTrue(
            error("""{"models":[{"baseUrl":"https://a.example.com/v1","modelId":"m"}],"amapWebKey":123}""")
                .contains("amapWebKey 必须是字符串"),
        )
        assertTrue(
            error("""{"models":[{"baseUrl":"https://a.example.com/v1","modelId":"m"}],"defaultModel":1}""")
                .contains("defaultModel"),
        )
    }

    @Test
    fun decodeRejectsUnknownDefaultModel() {
        val msg = error("""{"defaultModel":"不存在","models":[{"name":"A","baseUrl":"https://a.example.com/v1","modelId":"m"}]}""")
        assertTrue(msg, msg.contains("defaultModel"))
        assertTrue(msg, msg.contains("未匹配任何模型"))
    }

    @Test
    fun amapWebKeyFieldSemantics() {
        val base = """"models":[{"name":"A","baseUrl":"https://a.example.com/v1","modelId":"m"}]"""
        assertNull(ok("""{$base}""").amapWebKey)
        assertNull(ok("""{$base,"amapWebKey":null}""").amapWebKey)
        assertEquals("", ok("""{$base,"amapWebKey":""}""").amapWebKey)
        assertEquals("", ok("""{$base,"amapWebKey":"   "}""").amapWebKey)
        assertEquals("amap-xyz", ok("""{$base,"amapWebKey":" amap-xyz "}""").amapWebKey)
    }

    // ---------- buildProfiles ----------

    @Test
    fun buildProfilesPreservesIdsByIdThenNameAndGeneratesForNew() {
        val existing = listOf(
            ModelProfile("id-1", "go", "https://old.example.com/v1", "old-key", "old-model"),
            ModelProfile("id-2", "DeepSeek", "https://deepseek.example.com/v1", "key2", "deepseek-chat"),
        )
        val config = AppConfigFile(
            models = listOf(
                model(id = "id-1", name = "go-renamed", baseUrl = "https://new.example.com/v1", apiKey = "new-key", modelId = "new-model"),
                model(id = "other-device-id", name = "DeepSeek", baseUrl = "https://deepseek.example.com/v1", apiKey = "key2b", modelId = "deepseek-chat"),
                model(id = null, name = "Kimi", baseUrl = "https://api.moonshot.cn/v1", apiKey = "key3", modelId = "moonshot-v1-8k"),
            ),
            defaultModelIndex = 2,
        )
        val result = AppConfigFileCodec.buildProfiles(config, existing)
        assertEquals(3, result.profiles.size)
        assertEquals("id-1", result.profiles[0].id)
        assertEquals("go-renamed", result.profiles[0].name)
        assertEquals("https://new.example.com/v1", result.profiles[0].baseUrl)
        assertEquals("new-key", result.profiles[0].apiKey)
        assertEquals("new-model", result.profiles[0].modelId)

        assertEquals("id-2", result.profiles[1].id)
        assertEquals("key2b", result.profiles[1].apiKey)

        val newId = result.profiles[2].id
        assertTrue(newId.isNotBlank())
        assertNotEquals("id-1", newId)
        assertNotEquals("id-2", newId)
        assertEquals(newId, result.defaultProfileId)
        assertEquals("Kimi", result.profiles[2].name)
    }

    @Test
    fun buildProfilesHandlesDuplicateIdsAndNamesWithoutCollisions() {
        val existing = listOf(ModelProfile("id-1", "A", "https://a.example.com/v1", "k", "m"))
        val config = AppConfigFile(
            models = listOf(
                model(id = "id-1", name = "A"),
                model(id = "id-1", name = "A"),
                model(id = "id-1", name = "B"),
            ),
            defaultModelIndex = 1,
        )
        val result = AppConfigFileCodec.buildProfiles(config, existing)
        assertEquals("id-1", result.profiles[0].id)
        val ids = result.profiles.map { it.id }
        assertEquals(3, ids.toSet().size)
        assertEquals(ids[1], result.defaultProfileId)
    }

    @Test
    fun roundTripPreservesProfilesDefaultAndAmapKey() {
        val settings = AppSettings(
            profiles = listOf(
                ModelProfile("a", "A", "https://a.example.com/v1", "ka", "ma", supportsVision = true),
                ModelProfile("b", "B", "https://b.example.com/v1", "", "mb", supportsVision = false),
            ),
            defaultProfileId = "a",
            amapWebKey = "amap-roundtrip",
        )
        val config = ok(AppConfigFileCodec.encode(settings))
        val mapped = AppConfigFileCodec.buildProfiles(config, settings.profiles)
        assertEquals(settings.profiles, mapped.profiles)
        assertEquals("a", mapped.defaultProfileId)
        assertEquals("amap-roundtrip", config.amapWebKey)
    }

    @Test
    fun maskSecretHidesMiddle() {
        assertEquals("（未填写）", AppConfigFileCodec.maskSecret(""))
        assertEquals("（未填写）", AppConfigFileCodec.maskSecret("   "))
        assertEquals("••••••", AppConfigFileCodec.maskSecret("short"))
        assertEquals("sk-1…7890", AppConfigFileCodec.maskSecret("sk-1234567890"))
        assertNotNull(AppConfigFileCodec.maskSecret("123456789"))
    }
}
