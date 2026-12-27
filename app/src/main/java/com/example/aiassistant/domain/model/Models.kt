package com.example.aiassistant.domain.model

import kotlinx.serialization.Serializable

enum class ChatRole { SYSTEM, USER, ASSISTANT }

enum class MessageStatus { COMPLETE, STOPPED, ERROR }

enum class MessageSource { TEXT, VOICE }

enum class ConversationSource { TEXT, VOICE }

enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
data class Attachment(
    val path: String,
    val mime: String = "image/jpeg",
    val width: Int = 0,
    val height: Int = 0,
)

data class Conversation(
    val id: String,
    val title: String,
    val systemPrompt: String? = null,
    val profileId: String? = null,
    val source: ConversationSource = ConversationSource.TEXT,
    val createdAt: Long,
    val updatedAt: Long,
)

data class ChatMessage(
    val id: String,
    val conversationId: String,
    val role: ChatRole,
    val content: String,
    val reasoning: String? = null,
    val attachments: List<Attachment> = emptyList(),
    val modelLabel: String? = null,
    val status: MessageStatus = MessageStatus.COMPLETE,
    val error: String? = null,
    val source: MessageSource = MessageSource.TEXT,
    val createdAt: Long,
)

data class ModelProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val modelId: String,
    val supportsVision: Boolean = false,
)

@Serializable
data class PromptTemplate(
    val id: String,
    val name: String,
    val content: String,
)

@Serializable
data class WakeWord(
    val id: String,
    val text: String,
    val pinyin: List<String>,
    val createdAt: Long = 0L,
)

data class AppSettings(
    val profiles: List<ModelProfile> = emptyList(),
    val defaultProfileId: String? = null,
    val defaultSystemPrompt: String = "",
    val voiceSystemPrompt: String = DEFAULT_VOICE_PROMPT,
    val templates: List<PromptTemplate> = DEFAULT_TEMPLATES,
    val wakeWords: List<WakeWord> = listOf(DEFAULT_WAKE_WORD),
    val activeWakeWordId: String = DEFAULT_WAKE_WORD.id,
    val followUpTimeoutSec: Int = 10,
    val ttsRate: Float = 1.0f,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** 用户希望语音唤醒保持开启；App 回到前台时若服务未运行会自动恢复。 */
    val wakeEnabled: Boolean = false,
    /** 全双工语音打断（AI 说话时直接开口打断）；需本机 AEC 可用。 */
    val fullDuplexEnabled: Boolean = true,
    /** 助手人设：warm / cheerful / calm。 */
    val personaId: String = DEFAULT_PERSONA_ID,
    /** 共情回复与文本情绪识别（情绪韵律随之生效）。 */
    val emotionEnabled: Boolean = true,
    /** 仅唤醒词时播报一句本地语音回应（如「我在呢，请说」）；一口气说唤醒词+问题时不播。 */
    val wakeReplyEnabled: Boolean = true,
    /** 语音点歌使用的音乐 App：auto / qq / netease / qishui。 */
    val musicAppId: String = MUSIC_APP_AUTO,
    /** 高德开放平台 Web 服务 Key（用于把目的地/途经点解析为坐标）；持久化时加密。 */
    val amapWebKey: String = "",
    /** 语音唤醒后在系统顶部显示悬浮窗展示交互文本（需「显示在其他应用上层」权限）。 */
    val overlayEnabled: Boolean = true,
) {
    fun profile(id: String?): ModelProfile? = profiles.firstOrNull { it.id == id }

    fun effectiveProfile(profileId: String?): ModelProfile? =
        profile(profileId) ?: profile(defaultProfileId) ?: profiles.firstOrNull()

    fun activeWakeWord(): WakeWord =
        wakeWords.firstOrNull { it.id == activeWakeWordId } ?: wakeWords.firstOrNull() ?: DEFAULT_WAKE_WORD
}

const val DEFAULT_PERSONA_ID: String = "warm"

const val MUSIC_APP_AUTO: String = "auto"

const val DEFAULT_VOICE_PROMPT: String =
    "你正在通过语音与用户对话。先体会用户话语里的情绪，再用温暖、自然、口语化的简体中文回应，像可靠的朋友一样陪伴和帮助用户。" +
        "回答尽量简短，一般控制在三句话以内；不要使用 Markdown、列表、表格、代码块或网址；" +
        "如果问题需要看代码或长文，只做简短口头说明，并提示用户在屏幕上的对话记录中查看完整内容。"

val DEFAULT_WAKE_WORD = WakeWord(
    id = "default",
    text = "你好小助手",
    pinyin = listOf("nǐ", "hǎo", "xiǎo", "zhù", "shǒu"),
    createdAt = 0L,
)

val PRESET_WAKE_WORDS: List<WakeWord> = listOf(
    DEFAULT_WAKE_WORD,
    WakeWord("preset_xiaozhushou", "小助手", listOf("xiǎo", "zhù", "shǒu")),
    WakeWord("preset_nihaoxiaozhi", "你好小智", listOf("nǐ", "hǎo", "xiǎo", "zhì")),
    WakeWord("preset_xiaozhitongxue", "小智同学", listOf("xiǎo", "zhì", "tóng", "xué")),
    WakeWord("preset_nihaoxiaomei", "你好小美", listOf("nǐ", "hǎo", "xiǎo", "měi")),
)

val DEFAULT_TEMPLATES: List<PromptTemplate> = listOf(
    PromptTemplate("tpl_translate", "翻译成英文", "请把下面的内容翻译成自然、地道的英文，只给出译文：\n"),
    PromptTemplate("tpl_summary", "总结要点", "请用简洁的中文分点总结下面内容的要点：\n"),
    PromptTemplate("tpl_polish", "润色文字", "请在不改变原意的前提下，润色下面的文字，使其更通顺、专业：\n"),
    PromptTemplate("tpl_code", "解释代码", "请解释下面这段代码的作用、关键逻辑和潜在问题：\n"),
)
