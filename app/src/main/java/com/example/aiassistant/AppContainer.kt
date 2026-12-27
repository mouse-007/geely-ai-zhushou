package com.example.aiassistant

import android.content.Context
import com.example.aiassistant.data.remote.OpenAiClient
import com.example.aiassistant.data.repository.AttachmentStore
import com.example.aiassistant.data.repository.ChatRepository
import com.example.aiassistant.data.repository.ChatSessionStore
import com.example.aiassistant.data.repository.ExportManager
import com.example.aiassistant.data.settings.SettingsRepository
import com.example.aiassistant.device.AmapNavigator
import com.example.aiassistant.device.DeviceActionService
import com.example.aiassistant.device.MusicAppController
import com.example.aiassistant.voice.VoiceSelfCheck
import com.example.aiassistant.voice.VoiceSessionController
import com.example.aiassistant.voice.kws.WakeWordPhraseParser
import com.example.aiassistant.voice.model.SpeechModelManager
import com.example.aiassistant.weather.AndroidGpsLocationProvider
import com.example.aiassistant.weather.OpenMeteoClient
import com.example.aiassistant.weather.WeatherService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** 手动依赖容器：所有仓库、语音控制器、天气服务在进程内单例；聊天会话只保存在内存。 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settingsRepository: SettingsRepository by lazy { SettingsRepository(appContext) }
    val openAiClient: OpenAiClient by lazy { OpenAiClient() }
    val attachmentStore: AttachmentStore by lazy { AttachmentStore(appContext) }

    /** 唯一当前会话（纯内存，不落库）。 */
    val chatSessionStore: ChatSessionStore by lazy { ChatSessionStore() }

    val weatherService: WeatherService by lazy {
        WeatherService(
            locationProvider = AndroidGpsLocationProvider(appContext),
            client = OpenMeteoClient(),
        )
    }

    val chatRepository: ChatRepository by lazy {
        ChatRepository(
            sessionStore = chatSessionStore,
            settingsRepository = settingsRepository,
            openAiClient = openAiClient,
            attachmentStore = attachmentStore,
            weatherService = weatherService,
        )
    }

    val exportManager: ExportManager by lazy { ExportManager(chatSessionStore) }

    val speechModelManager: SpeechModelManager by lazy { SpeechModelManager(appContext) }

    val wakeWordParser: WakeWordPhraseParser by lazy {
        val tokens = WakeWordPhraseParser.parseTokenSet(speechModelManager.readKwsTokensFromAssets())
        WakeWordPhraseParser(tokens)
    }

    val musicAppController: MusicAppController by lazy { MusicAppController(appContext) }
    val amapNavigator: AmapNavigator by lazy { AmapNavigator() }
    val deviceActionService: DeviceActionService by lazy {
        DeviceActionService(appContext, musicAppController, amapNavigator)
    }

    val voiceController: VoiceSessionController by lazy {
        VoiceSessionController(
            context = appContext,
            appScope = applicationScope,
            settingsRepository = settingsRepository,
            chatRepository = chatRepository,
            modelManager = speechModelManager,
            parser = wakeWordParser,
            deviceActionService = deviceActionService,
        )
    }

    val voiceSelfCheck: VoiceSelfCheck by lazy {
        VoiceSelfCheck(appContext, speechModelManager, wakeWordParser)
    }

    init {
        applicationScope.launch(Dispatchers.IO) {
            runCatching { cleanupLegacyChatData() }
            runCatching { speechModelManager.ensureBundledModels() }
        }
    }

    /** 旧版本把聊天记录存在 Room 和本地图片文件里；升级后按「不记录会话历史」要求全部清除。 */
    private fun cleanupLegacyChatData() {
        val dbFile = appContext.getDatabasePath("ai_assistant.db")
        listOf(dbFile, File(dbFile.path + "-wal"), File(dbFile.path + "-shm"), File(dbFile.path + "-journal"))
            .forEach { f -> runCatching { if (f.exists()) f.delete() } }
        val attachmentsDir = File(appContext.filesDir, "attachments")
        attachmentsDir.listFiles()?.forEach { f ->
            runCatching { if (f.isDirectory) f.deleteRecursively() else f.delete() }
        }
    }
}
