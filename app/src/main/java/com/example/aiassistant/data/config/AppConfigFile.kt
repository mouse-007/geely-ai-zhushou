package com.example.aiassistant.data.config

import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.ModelProfile
import com.example.aiassistant.util.ApiUrl
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.UUID

const val APP_CONFIG_VERSION = 1
private const val MAX_CONFIG_MODELS = 100

/** 配置文件中单个大模型配置项（API Key 为明文）。 */
data class ConfigModel(
    val id: String? = null,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val modelId: String,
    val supportsVision: Boolean = false,
)

/**
 * 大模型（多套配置）+ 高德 Key 配置文件模型。
 * [amapWebKey] 为 null 表示文件未提供该字段（导入时保留本机原 Key），空串表示清除。
 */
data class AppConfigFile(
    val version: Int = APP_CONFIG_VERSION,
    val models: List<ConfigModel>,
    val defaultModelIndex: Int,
    val amapWebKey: String? = null,
) {
    val defaultModel: ConfigModel
        get() = models.getOrNull(defaultModelIndex) ?: models.firstOrNull()
            ?: ConfigModel(name = "", baseUrl = "", modelId = "")
}

sealed interface ConfigParseResult {
    data class Ok(val config: AppConfigFile) : ConfigParseResult
    data class Error(val message: String) : ConfigParseResult
}

data class ImportedProfiles(
    val profiles: List<ModelProfile>,
    val defaultProfileId: String,
)

/**
 * 配置文件（JSON）编解码：只包含全部大模型配置（含默认模型选择）与高德 Web 服务 Key，
 * 不包含聊天记录、唤醒词、人设、浮窗等其他设置。
 */
@OptIn(ExperimentalSerializationApi::class)
object AppConfigFileCodec {
    private val prettyJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }
    private val plainJson = Json

    /** 导出当前全部模型配置（明文 API Key）、默认模型引用与高德 Key；无模型时输出空模板。 */
    fun encode(settings: AppSettings): String {
        val profiles = settings.profiles
        val default = settings.effectiveProfile(null)
        val defaultRef = default?.let { profile ->
            val name = profile.name.trim()
            if (name.isNotEmpty() && profiles.count { it.name.trim() == name } == 1) name else profile.id
        }.orEmpty()
        val root = buildJsonObject {
            put("version", APP_CONFIG_VERSION)
            put("defaultModel", defaultRef)
            put("models", buildJsonArray {
                profiles.forEach { profile ->
                    add(buildJsonObject {
                        put("id", profile.id)
                        put("name", profile.name)
                        put("baseUrl", ApiUrl.normalizeBase(profile.baseUrl) ?: profile.baseUrl.trim())
                        put("apiKey", profile.apiKey)
                        put("modelId", profile.modelId)
                        put("supportsVision", profile.supportsVision)
                    })
                }
            })
            put("amapWebKey", settings.amapWebKey.trim())
        }
        return prettyJson.encodeToString(JsonElement.serializer(), root)
    }

    /** 解析并校验可编辑配置文件；错误信息为中文，并标明第几个模型/哪个字段。 */
    fun decode(raw: String): ConfigParseResult {
        val text = raw.removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return ConfigParseResult.Error("配置文件为空")
        val root = try {
            plainJson.parseToJsonElement(text)
        } catch (_: Exception) {
            return ConfigParseResult.Error("配置文件不是有效的 JSON，请检查括号、引号和逗号")
        } as? JsonObject ?: return ConfigParseResult.Error("配置文件根节点必须是 JSON 对象")

        val version = when (val el = root["version"]) {
            null, is JsonNull -> APP_CONFIG_VERSION
            else -> {
                val v = (el as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                    ?: return ConfigParseResult.Error("version 必须是整数")
                if (v < 1) return ConfigParseResult.Error("version 必须大于等于 1")
                if (v > APP_CONFIG_VERSION) {
                    return ConfigParseResult.Error("配置文件版本 $v 高于当前支持的版本 $APP_CONFIG_VERSION，请升级 App")
                }
                v
            }
        }

        val modelsArray = when (val el = root["models"]) {
            null, is JsonNull -> return ConfigParseResult.Error("缺少 models 字段（至少需要一个模型配置）")
            is JsonArray -> el
            else -> return ConfigParseResult.Error("models 必须是数组")
        }
        if (modelsArray.isEmpty()) return ConfigParseResult.Error("models 不能为空，至少需要一个模型配置")
        if (modelsArray.size > MAX_CONFIG_MODELS) {
            return ConfigParseResult.Error("models 数量过多（最多 $MAX_CONFIG_MODELS 个）")
        }

        val models = ArrayList<ConfigModel>(modelsArray.size)
        for ((index, item) in modelsArray.withIndex()) {
            val label = "第 ${index + 1} 个模型"
            val obj = item as? JsonObject ?: return ConfigParseResult.Error("$label：必须是 JSON 对象")

            val id = when (val el = obj["id"]) {
                null, is JsonNull -> null
                is JsonPrimitive -> {
                    if (!el.isString) return ConfigParseResult.Error("$label：id 必须是字符串")
                    el.content.trim().takeIf { it.isNotEmpty() }
                }
                else -> return ConfigParseResult.Error("$label：id 必须是字符串")
            }
            val rawName = when (val el = obj["name"]) {
                null, is JsonNull -> ""
                is JsonPrimitive -> {
                    if (!el.isString) return ConfigParseResult.Error("$label：配置名称 name 必须是字符串")
                    el.content.trim()
                }
                else -> return ConfigParseResult.Error("$label：配置名称 name 必须是字符串")
            }
            val modelId = when (val el = obj["modelId"]) {
                null, is JsonNull -> ""
                is JsonPrimitive -> {
                    if (!el.isString) return ConfigParseResult.Error("$label：模型名 modelId 必须是字符串")
                    el.content.trim()
                }
                else -> return ConfigParseResult.Error("$label：模型名 modelId 必须是字符串")
            }
            if (modelId.isEmpty()) return ConfigParseResult.Error("$label：模型名不能为空")
            val name = rawName.ifEmpty { modelId }

            val rawBaseUrl = when (val el = obj["baseUrl"]) {
                null, is JsonNull -> ""
                is JsonPrimitive -> {
                    if (!el.isString) return ConfigParseResult.Error("$label：baseUrl 必须是字符串")
                    el.content.trim()
                }
                else -> return ConfigParseResult.Error("$label：baseUrl 必须是字符串")
            }
            if (rawBaseUrl.isEmpty()) return ConfigParseResult.Error("$label：Base URL 不能为空")
            ApiUrl.validate(rawBaseUrl)?.let { urlError ->
                val detail = if (urlError.startsWith("Base URL")) urlError else "Base URL $urlError"
                return ConfigParseResult.Error("$label：$detail")
            }
            val normalizedBaseUrl = ApiUrl.normalizeBase(rawBaseUrl)
                ?: return ConfigParseResult.Error("$label：Base URL 格式不正确")

            val apiKey = when (val el = obj["apiKey"]) {
                null, is JsonNull -> ""
                is JsonPrimitive -> {
                    if (!el.isString) return ConfigParseResult.Error("$label：apiKey 必须是字符串")
                    el.content.trim()
                }
                else -> return ConfigParseResult.Error("$label：apiKey 必须是字符串")
            }
            val supportsVision = when (val el = obj["supportsVision"]) {
                null, is JsonNull -> false
                is JsonPrimitive -> {
                    if (el.isString) return ConfigParseResult.Error("$label：supportsVision 必须是 true 或 false")
                    el.booleanOrNull ?: return ConfigParseResult.Error("$label：supportsVision 必须是 true 或 false")
                }
                else -> return ConfigParseResult.Error("$label：supportsVision 必须是 true 或 false")
            }
            models += ConfigModel(
                id = id,
                name = name,
                baseUrl = normalizedBaseUrl,
                apiKey = apiKey,
                modelId = modelId,
                supportsVision = supportsVision,
            )
        }

        val defaultRaw = when (val el = root["defaultModel"]) {
            null, is JsonNull -> null
            is JsonPrimitive -> {
                if (!el.isString) return ConfigParseResult.Error("defaultModel 必须是模型名称或 id 字符串")
                el.content.trim().takeIf { it.isNotEmpty() }
            }
            else -> return ConfigParseResult.Error("defaultModel 必须是模型名称或 id 字符串")
        }
        val defaultIndex = if (defaultRaw == null) {
            0
        } else {
            val byId = models.indexOfFirst { !it.id.isNullOrEmpty() && it.id == defaultRaw }
            val matched = if (byId >= 0) byId else models.indexOfFirst { it.name == defaultRaw }
            if (matched < 0) {
                return ConfigParseResult.Error("defaultModel「$defaultRaw」未匹配任何模型，请填写 models 中的配置名称或 id")
            }
            matched
        }

        val amapWebKey = when (val el = root["amapWebKey"]) {
            null, is JsonNull -> null
            is JsonPrimitive -> {
                if (!el.isString) return ConfigParseResult.Error("amapWebKey 必须是字符串")
                el.content.trim()
            }
            else -> return ConfigParseResult.Error("amapWebKey 必须是字符串")
        }

        return ConfigParseResult.Ok(
            AppConfigFile(
                version = version,
                models = models,
                defaultModelIndex = defaultIndex,
                amapWebKey = amapWebKey,
            ),
        )
    }

    /**
     * 将导入的模型映射为 [ModelProfile]：优先按 id、其次按配置名称匹配已有模型以保留原 id，
     * 否则生成新的 UUID；并返回默认模型对应的 profile id。
     */
    fun buildProfiles(config: AppConfigFile, existingProfiles: List<ModelProfile>): ImportedProfiles {
        require(config.models.isNotEmpty()) { "models 不能为空" }
        val existingById = existingProfiles.associateBy { it.id }
        val existingByName = existingProfiles.groupBy { it.name.trim() }
        val usedIds = mutableSetOf<String>()
        val ids = config.models.map { model ->
            val byId = model.id?.let { existingById[it] }?.takeIf { it.id !in usedIds }
            val byName = existingByName[model.name]?.firstOrNull { it.id !in usedIds }
            val reused = byId ?: byName
            val id = reused?.id ?: generateUniqueId(usedIds)
            usedIds += id
            id
        }
        val profiles = config.models.mapIndexed { index, model ->
            ModelProfile(
                id = ids[index],
                name = model.name,
                baseUrl = model.baseUrl,
                apiKey = model.apiKey,
                modelId = model.modelId,
                supportsVision = model.supportsVision,
            )
        }
        val defaultId = ids[config.defaultModelIndex.coerceIn(0, ids.lastIndex)]
        return ImportedProfiles(profiles = profiles, defaultProfileId = defaultId)
    }

    /** 密钥掩码，用于确认/展示场景。 */
    fun maskSecret(secret: String): String {
        val s = secret.trim()
        if (s.isEmpty()) return "（未填写）"
        if (s.length <= 8) return "••••••"
        return "${s.take(4)}…${s.takeLast(4)}"
    }

    private fun generateUniqueId(used: Set<String>): String {
        var id: String
        do {
            id = UUID.randomUUID().toString()
        } while (id in used)
        return id
    }
}
