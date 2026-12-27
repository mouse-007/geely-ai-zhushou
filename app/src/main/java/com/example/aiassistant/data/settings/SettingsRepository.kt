package com.example.aiassistant.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.aiassistant.domain.model.AppSettings
import com.example.aiassistant.domain.model.DEFAULT_PERSONA_ID
import com.example.aiassistant.domain.model.DEFAULT_TEMPLATES
import com.example.aiassistant.domain.model.DEFAULT_VOICE_PROMPT
import com.example.aiassistant.domain.model.DEFAULT_WAKE_WORD
import com.example.aiassistant.domain.model.MUSIC_APP_AUTO
import com.example.aiassistant.domain.model.ModelProfile
import com.example.aiassistant.domain.model.PromptTemplate
import com.example.aiassistant.domain.model.ThemeMode
import com.example.aiassistant.domain.model.WakeWord
import com.example.aiassistant.util.CryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "ai_assistant_settings")

@Serializable
data class StoredProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val encryptedApiKey: String,
    val modelId: String,
    val supportsVision: Boolean = false,
)

class SettingsRepository(
    context: Context,
    private val crypto: CryptoManager = CryptoManager(),
) {
    private val dataStore = context.applicationContext.settingsDataStore
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val settings: Flow<AppSettings> = dataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map { parse(it) }
        .flowOn(Dispatchers.IO)

    private object Keys {
        val profiles = stringPreferencesKey("profiles_json")
        val defaultProfileId = stringPreferencesKey("default_profile_id")
        val defaultSystemPrompt = stringPreferencesKey("default_system_prompt")
        val voiceSystemPrompt = stringPreferencesKey("voice_system_prompt")
        val templates = stringPreferencesKey("templates_json")
        val wakeWords = stringPreferencesKey("wake_words_json")
        val activeWakeWordId = stringPreferencesKey("active_wake_word_id")
        val followUpTimeout = intPreferencesKey("follow_up_timeout_sec")
        val ttsRate = floatPreferencesKey("tts_rate")
        val themeMode = stringPreferencesKey("theme_mode")
        val wakeEnabled = booleanPreferencesKey("wake_enabled")
        val fullDuplexEnabled = booleanPreferencesKey("full_duplex_enabled")
        val personaId = stringPreferencesKey("persona_id")
        val emotionEnabled = booleanPreferencesKey("emotion_enabled")
        val wakeReplyEnabled = booleanPreferencesKey("wake_reply_enabled")
        val musicAppId = stringPreferencesKey("music_app_id")
        val amapWebKey = stringPreferencesKey("amap_web_key")
        val overlayEnabled = booleanPreferencesKey("overlay_enabled")
    }

    private fun parse(prefs: Preferences): AppSettings {
        val profiles = decodeProfiles(prefs[Keys.profiles])
        val defaultId = prefs[Keys.defaultProfileId]?.takeIf { id -> profiles.any { it.id == id } }
            ?: profiles.firstOrNull()?.id
        val templates = prefs[Keys.templates]?.let { raw ->
            runCatching { json.decodeFromString<List<PromptTemplate>>(raw) }.getOrNull()
        } ?: DEFAULT_TEMPLATES
        val wakeWords = prefs[Keys.wakeWords]?.let { raw ->
            runCatching { json.decodeFromString<List<WakeWord>>(raw) }.getOrNull()
        }?.takeIf { it.isNotEmpty() } ?: listOf(DEFAULT_WAKE_WORD)
        val activeWakeId = prefs[Keys.activeWakeWordId]?.takeIf { id -> wakeWords.any { it.id == id } }
            ?: wakeWords.first().id
        val theme = prefs[Keys.themeMode]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM
        return AppSettings(
            profiles = profiles,
            defaultProfileId = defaultId,
            defaultSystemPrompt = prefs[Keys.defaultSystemPrompt] ?: "",
            voiceSystemPrompt = prefs[Keys.voiceSystemPrompt] ?: DEFAULT_VOICE_PROMPT,
            templates = templates,
            wakeWords = wakeWords,
            activeWakeWordId = activeWakeId,
            followUpTimeoutSec = (prefs[Keys.followUpTimeout] ?: 10).coerceIn(5, 30),
            ttsRate = (prefs[Keys.ttsRate] ?: 1.0f).coerceIn(0.8f, 1.3f),
            themeMode = theme,
            wakeEnabled = prefs[Keys.wakeEnabled] ?: false,
            fullDuplexEnabled = prefs[Keys.fullDuplexEnabled] ?: true,
            personaId = prefs[Keys.personaId]?.takeIf { it.isNotBlank() } ?: DEFAULT_PERSONA_ID,
            emotionEnabled = prefs[Keys.emotionEnabled] ?: true,
            wakeReplyEnabled = prefs[Keys.wakeReplyEnabled] ?: true,
            musicAppId = prefs[Keys.musicAppId]?.takeIf { it.isNotBlank() } ?: MUSIC_APP_AUTO,
            amapWebKey = prefs[Keys.amapWebKey]?.takeIf { it.isNotBlank() }
                ?.let { enc -> runCatching { crypto.decrypt(enc) }.getOrNull() }
                .orEmpty(),
            overlayEnabled = prefs[Keys.overlayEnabled] ?: true,
        )
    }

    private fun decodeProfiles(raw: String?): List<ModelProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        val stored = runCatching { json.decodeFromString<List<StoredProfile>>(raw) }.getOrNull() ?: return emptyList()
        return stored.map {
            ModelProfile(
                id = it.id,
                name = it.name,
                baseUrl = it.baseUrl,
                apiKey = crypto.decrypt(it.encryptedApiKey),
                modelId = it.modelId,
                supportsVision = it.supportsVision,
            )
        }
    }

    private fun encodeProfiles(profiles: List<ModelProfile>): String {
        val stored = profiles.map {
            StoredProfile(
                id = it.id,
                name = it.name,
                baseUrl = it.baseUrl,
                encryptedApiKey = crypto.encrypt(it.apiKey),
                modelId = it.modelId,
                supportsVision = it.supportsVision,
            )
        }
        return json.encodeToString(stored)
    }

    private fun profilesOf(prefs: Preferences): List<ModelProfile> = decodeProfiles(prefs[Keys.profiles])

    suspend fun saveProfile(profile: ModelProfile, makeDefault: Boolean = false) {
        dataStore.edit { prefs ->
            val existing = profilesOf(prefs).toMutableList()
            val index = existing.indexOfFirst { it.id == profile.id }
            if (index >= 0) existing[index] = profile else existing.add(profile)
            prefs[Keys.profiles] = encodeProfiles(existing)
            val currentDefault = prefs[Keys.defaultProfileId]
            if (makeDefault || currentDefault.isNullOrBlank() || existing.none { it.id == currentDefault }) {
                prefs[Keys.defaultProfileId] = profile.id
            }
        }
    }

    suspend fun deleteProfile(id: String) {
        dataStore.edit { prefs ->
            val remaining = profilesOf(prefs).filterNot { it.id == id }
            prefs[Keys.profiles] = encodeProfiles(remaining)
            val currentDefault = prefs[Keys.defaultProfileId]
            if (currentDefault == id || currentDefault.isNullOrBlank()) {
                if (remaining.isEmpty()) prefs.remove(Keys.defaultProfileId) else prefs[Keys.defaultProfileId] = remaining.first().id
            }
        }
    }

    suspend fun setDefaultProfile(id: String) {
        dataStore.edit { prefs ->
            if (profilesOf(prefs).any { it.id == id }) prefs[Keys.defaultProfileId] = id
        }
    }

    /** 一次性替换全部模型配置并设置默认模型（用于导入/编辑配置文件）；不修改其他设置。 */
    suspend fun replaceProfiles(profiles: List<ModelProfile>, defaultProfileId: String) {
        val resolvedDefault = profiles.firstOrNull { it.id == defaultProfileId }?.id ?: profiles.firstOrNull()?.id
        dataStore.edit { prefs ->
            if (profiles.isEmpty()) {
                prefs.remove(Keys.profiles)
            } else {
                prefs[Keys.profiles] = encodeProfiles(profiles)
            }
            if (resolvedDefault == null) {
                prefs.remove(Keys.defaultProfileId)
            } else {
                prefs[Keys.defaultProfileId] = resolvedDefault
            }
        }
    }

    suspend fun setDefaultSystemPrompt(text: String) {
        dataStore.edit { it[Keys.defaultSystemPrompt] = text }
    }

    suspend fun setVoiceSystemPrompt(text: String) {
        dataStore.edit { it[Keys.voiceSystemPrompt] = text }
    }

    suspend fun saveTemplate(template: PromptTemplate) {
        dataStore.edit { prefs ->
            val all = parse(prefs).templates.toMutableList()
            val index = all.indexOfFirst { it.id == template.id }
            if (index >= 0) all[index] = template else all.add(template)
            prefs[Keys.templates] = json.encodeToString(all)
        }
    }

    suspend fun deleteTemplate(id: String) {
        dataStore.edit { prefs ->
            val all = parse(prefs).templates.filterNot { it.id == id }
            prefs[Keys.templates] = json.encodeToString(all)
        }
    }

    suspend fun saveWakeWord(word: WakeWord, makeActive: Boolean = false) {
        dataStore.edit { prefs ->
            val all = parse(prefs).wakeWords.toMutableList()
            val index = all.indexOfFirst { it.id == word.id }
            if (index >= 0) all[index] = word else all.add(word)
            prefs[Keys.wakeWords] = json.encodeToString(all)
            if (makeActive || prefs[Keys.activeWakeWordId].isNullOrBlank()) {
                prefs[Keys.activeWakeWordId] = word.id
            }
        }
    }

    suspend fun deleteWakeWord(id: String) {
        if (id == DEFAULT_WAKE_WORD.id) return
        dataStore.edit { prefs ->
            val all = parse(prefs).wakeWords.filterNot { it.id == id }.ifEmpty { listOf(DEFAULT_WAKE_WORD) }
            prefs[Keys.wakeWords] = json.encodeToString(all)
            if (prefs[Keys.activeWakeWordId] == id) {
                prefs[Keys.activeWakeWordId] = all.first().id
            }
        }
    }

    suspend fun setActiveWakeWord(id: String) {
        dataStore.edit { prefs ->
            if (parse(prefs).wakeWords.any { it.id == id }) prefs[Keys.activeWakeWordId] = id
        }
    }

    suspend fun setFollowUpTimeout(sec: Int) {
        dataStore.edit { it[Keys.followUpTimeout] = sec.coerceIn(5, 30) }
    }

    suspend fun setTtsRate(rate: Float) {
        dataStore.edit { it[Keys.ttsRate] = rate.coerceIn(0.8f, 1.3f) }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.themeMode] = mode.name }
    }

    suspend fun setWakeEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.wakeEnabled] = enabled }
    }

    suspend fun setFullDuplexEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.fullDuplexEnabled] = enabled }
    }

    suspend fun setPersonaId(id: String) {
        dataStore.edit { it[Keys.personaId] = id }
    }

    suspend fun setEmotionEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.emotionEnabled] = enabled }
    }

    suspend fun setWakeReplyEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.wakeReplyEnabled] = enabled }
    }

    suspend fun setMusicAppId(id: String) {
        dataStore.edit { it[Keys.musicAppId] = id.trim().ifEmpty { MUSIC_APP_AUTO } }
    }

    suspend fun setAmapWebKey(key: String) {
        val trimmed = key.trim()
        dataStore.edit { prefs ->
            if (trimmed.isEmpty()) prefs.remove(Keys.amapWebKey)
            else prefs[Keys.amapWebKey] = crypto.encrypt(trimmed)
        }
    }

    suspend fun setOverlayEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.overlayEnabled] = enabled }
    }
}
