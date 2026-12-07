package com.rasto.assistant

import android.app.Application
import com.rasto.assistant.ai.AgentEngine
import com.rasto.assistant.ai.ConversationContext
import com.rasto.assistant.ai.llm.LlmClient
import com.rasto.assistant.ai.llm.LlmFactory
import com.rasto.assistant.audio.AndroidSpeechToText
import com.rasto.assistant.audio.OfflineSpeechToText
import com.rasto.assistant.audio.TtsEngine
import com.rasto.assistant.audio.VoskModelManager
import com.rasto.assistant.audio.WakeWordEngine
import com.rasto.assistant.data.RastoDatabase
import com.rasto.assistant.data.SecureStore
import com.rasto.assistant.data.SettingsRepository
import com.rasto.assistant.service.AssistantController
import com.rasto.assistant.tools.AirplaneModeTool
import com.rasto.assistant.tools.AlarmTool
import com.rasto.assistant.tools.AppLauncherTool
import com.rasto.assistant.tools.AssistantControlTool
import com.rasto.assistant.tools.BatteryTool
import com.rasto.assistant.tools.BluetoothTool
import com.rasto.assistant.tools.BrightnessTool
import com.rasto.assistant.tools.CalculatorTool
import com.rasto.assistant.tools.CallLogTool
import com.rasto.assistant.tools.TelegramSendTool
import com.rasto.assistant.tools.ContactLookupTool
import com.rasto.assistant.tools.CurrencyTool
import com.rasto.assistant.tools.FileSearchTool
import com.rasto.assistant.tools.FlashlightTool
import com.rasto.assistant.tools.MediaControlTool
import com.rasto.assistant.tools.MemoryTool
import com.rasto.assistant.tools.MobileDataTool
import com.rasto.assistant.tools.NavigationTool
import com.rasto.assistant.tools.NewsTool
import com.rasto.assistant.tools.NotesTool
import com.rasto.assistant.tools.OpenSettingsTool
import com.rasto.assistant.tools.PhoneCallTool
import com.rasto.assistant.tools.PhoneModeTool
import com.rasto.assistant.tools.ReminderTool
import com.rasto.assistant.tools.SayTool
import com.rasto.assistant.tools.StorageTool
import com.rasto.assistant.tools.SystemInfoTool
import com.rasto.assistant.tools.TimeDateTool
import com.rasto.assistant.tools.TimerTool
import com.rasto.assistant.tools.ToolRegistry
import com.rasto.assistant.tools.TranslateTool
import com.rasto.assistant.tools.UnitConvertTool
import com.rasto.assistant.tools.VolumeTool
import com.rasto.assistant.tools.WeatherTool
import com.rasto.assistant.tools.WebSearchTool
import com.rasto.assistant.tools.WhatsAppReadTool
import com.rasto.assistant.tools.WhatsAppSendTool
import com.rasto.assistant.tools.WifiTool
import com.rasto.assistant.tools.YouTubeTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Elle yazılmış bağımlılık kabı (Hilt/Koin yerine: daha az derleme riski, aynı test edilebilirlik). */
class AppContainer(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db: RastoDatabase by lazy { RastoDatabase.create(app) }
    val settings = SettingsRepository(app, scope)
    val secure = SecureStore(app)
    val models = VoskModelManager(app)
    val tts: TtsEngine by lazy { TtsEngine(app) }
    val wake = WakeWordEngine(app, models)
    val androidStt = AndroidSpeechToText(app) { settings.state.value.localeTag }
    val offlineStt = OfflineSpeechToText(app, models) { settings.state.value.noiseSuppression }
    val convo = ConversationContext()

    val registry = ToolRegistry(
        listOf(
            FlashlightTool(), VolumeTool(), BrightnessTool(), MediaControlTool(), BluetoothTool(), WifiTool(),
            MobileDataTool(), AirplaneModeTool(), OpenSettingsTool(), BatteryTool(), StorageTool(), SystemInfoTool(),
            TimeDateTool(), AppLauncherTool(), PhoneCallTool(), ContactLookupTool(), CallLogTool(),
            WhatsAppReadTool(), WhatsAppSendTool(), TelegramSendTool(), com.rasto.assistant.tools.AppMessageTool(), com.rasto.assistant.tools.SocialStatsTool(), com.rasto.assistant.tools.YouTubeStudioTool(), com.rasto.assistant.tools.AppTaskTool(), YouTubeTool(), AlarmTool(), TimerTool(), ReminderTool(),
            NotesTool(), MemoryTool(), CalculatorTool(), UnitConvertTool(), WebSearchTool(), NewsTool(),
            WeatherTool(), CurrencyTool(), TranslateTool(), NavigationTool(), FileSearchTool(),
            AssistantControlTool(), SayTool(), PhoneModeTool(),
            com.rasto.assistant.tools.TodoTool(), com.rasto.assistant.tools.AgendaTool(), com.rasto.assistant.tools.SmsTool(),
            com.rasto.assistant.tools.CalendarTool(), com.rasto.assistant.tools.NotificationsTool(), com.rasto.assistant.tools.ScreenActionTool(),
            com.rasto.assistant.tools.WebPageTool(), com.rasto.assistant.tools.WhatsAppDraftTool(),
            com.rasto.assistant.tools.MediaFindTool(), com.rasto.assistant.tools.ShareFileTool(), com.rasto.assistant.tools.CameraTool(),
        )
    )

    val onDevice = com.rasto.assistant.ai.ondevice.OnDeviceAi(app, scope)
    val gemmaStt = com.rasto.assistant.audio.GemmaSpeechToText(app, { settings.state.value.noiseSuppression }) { f -> onDevice.transcribe(f) }
    val agent: AgentEngine by lazy { AgentEngine(this) }
    val controller = AssistantController(this)

    /**
     * Cevap yazmak (özet, çeviri, genel kültür) için yapay zekâ: önce bulut sağlayıcı, yoksa telefondaki açık kaynak model.
     * Telefondaki küçük model araç planlamada kullanılmaz (komutları yerel motor anlar).
     */
    fun answerLlm(): LlmClient? {
        llm()?.let { return it }
        val s = settings.state.value
        // Gemma 4 indirildiyse her zaman onu kullan (en iyi Türkçe anlayan model)
        val gemmaReady = onDevice.readyModels().any { it.id == "gemma4-e2b" }
        return if (s.useOnDeviceAi) onDevice.client(if (gemmaReady) "gemma4-e2b" else s.localModel) else null
    }

    /** Kullanıcının ayarladığı bulut yapay zekâ sağlayıcısı (yoksa null → yerel motor). */
    fun llm(): LlmClient? {
        val s = settings.state.value
        return LlmFactory.create(s.aiProvider, s.effectiveBaseUrl, s.effectiveModel, secure.get(SecureStore.AI_KEY))
    }
}
