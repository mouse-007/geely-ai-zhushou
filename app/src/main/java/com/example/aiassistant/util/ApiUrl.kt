package com.example.aiassistant.util

import java.net.URI

/**
 * OpenAI 兼容接口的 Base URL 规范化与校验。
 * 允许用户填写 https://host/v1、https://host/v1/chat/completions 或省略协议的 host/v1。
 */
object ApiUrl {
    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

    /** 返回规范化后的 Base URL（不带末尾 /chat/completions 或 /models），非法时返回 null。 */
    fun normalizeBase(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        if (!s.contains("://")) {
            s = "https://$s"
        }
        val uri = try {
            URI(s)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        if (host.isBlank()) return null
        if (scheme == "http" && host !in LOCAL_HOSTS) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        var path = uri.rawPath?.trimEnd('/') ?: ""
        if (path.endsWith("/chat/completions")) {
            path = path.removeSuffix("/chat/completions").trimEnd('/')
        } else if (path.endsWith("/models")) {
            path = path.removeSuffix("/models").trimEnd('/')
        }
        // OpenCode Go 的 OpenAI 兼容接口挂在 /openai/v1 下；兼容用户只填文档首页 Base URL 的情况
        if ((host == "opencode.ai" || host.endsWith(".opencode.ai")) && path == "/inference/go") {
            path = "/inference/go/openai/v1"
        }
        val port = if (uri.port == -1) "" else ":${uri.port}"
        return "$scheme://$host$port$path"
    }

    /** 返回给用户看的错误说明；合法时返回 null。 */
    fun validate(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "请输入 Base URL"
        val withScheme = if (!trimmed.contains("://")) "https://$trimmed" else trimmed
        val uri = try {
            URI(withScheme)
        } catch (_: Exception) {
            return "Base URL 格式不正确"
        }
        val scheme = uri.scheme?.lowercase() ?: return "Base URL 格式不正确"
        if (scheme != "http" && scheme != "https") return "Base URL 只支持 http/https"
        val host = uri.host?.lowercase() ?: return "Base URL 格式不正确"
        if (host.isBlank()) return "Base URL 格式不正确"
        if (scheme == "http" && host !in LOCAL_HOSTS) {
            return "远程地址必须使用 HTTPS（仅 localhost / 10.0.2.2 允许 HTTP）"
        }
        if (uri.rawQuery != null || uri.rawFragment != null) return "Base URL 不能包含查询参数或片段"
        if (normalizeBase(withScheme) == null) return "Base URL 格式不正确"
        return null
    }

    fun chatCompletions(baseUrl: String): String {
        val base = normalizeBase(baseUrl) ?: baseUrl.trim().trimEnd('/')
        return "$base/chat/completions"
    }

    fun models(baseUrl: String): String {
        val base = normalizeBase(baseUrl) ?: baseUrl.trim().trimEnd('/')
        return "$base/models"
    }
}
