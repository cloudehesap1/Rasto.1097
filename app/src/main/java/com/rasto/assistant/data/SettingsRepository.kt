package com.rasto.assistant.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "rasto_settings")

enum class AiProviderType(val label: String, val defaultBaseUrl: String, val defaultModel: String) {
    NONE("Kapalı (yalnızca yerel)", "", ""),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-flash-latest"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    GROQ("Groq (ücretsiz katman)", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "meta-llama/llama-3.3-70b-instruct:free"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
    ANTHROPIC("Anthropic Claude", "https://api.anthropic.com/v1", "claude-haiku-5-5"),
    CUSTOM("Özel (OpenAI uyumlu)", "", ""),
}

enum class SttMode(val label: String) {
    AUTO("Otomatik (Android, olmazsa çevrimdışı)"),
    ANDROID("Android ses tanıma"),
    OFFLINE("Yalnızca çevrimdışı (Vosk)"),
    GEMMA("Gemma 4 dinlesin (telefonda, internetsiz)"),
}

data class AppSettings(
    val sensitivity: Int = 2,
    val wakeVariants: String = "",
    val sayListening: Boolean = true,
    val beepOnWake: Boolean = true,
    val ttsRate: Float = 1.0f,
    val ttsPitch: Float = 1.0f,
    val ttsVoice: String = "",
    /** Seslendirme motoru paketi ("" = telefonun varsayılanı) */
    val ttsEngine: String = "",
    val ttsVolume: Float = 1.0f,
    val sttMode: SttMode = SttMode.AUTO,
    val language: String = "tr",
    val followUp: Boolean = true,
    val bargeIn: Boolean = true,
    val announceWhatsApp: Boolean = true,
    val readWhatsAppContent: Boolean = false,
    val aiProvider: AiProviderType = AiProviderType.NONE,
    val aiBaseUrl: String = "",
    val aiModel: String = "",
    val defaultCity: String = "İstanbul",
    val keepCpuAwake: Boolean = true,
    val saveConversations: Boolean = true,
    val memoryEnabled: Boolean = true,
    val speakChatReplies: Boolean = false,
    val noiseSuppression: Boolean = true,
    val localFirst: Boolean = true,
    val onboardingDone: Boolean = false,
    /** Şarkıların açılacağı YouTube uygulaması (boş = otomatik) */
    val youtubePackage: String = "",
    val keepWhatsAppHistory: Boolean = true,
    val autoTranslateMessages: Boolean = true,
    /** Telefondaki yapay zekâ modeli (boş = indirilmiş en büyük model) */
    val localModel: String = "",
    val useOnDeviceAi: Boolean = true,
    /** Telefon açılınca "ROZA'yı başlat" bildirimi göster */
    val bootPrompt: Boolean = true,
    /** Bluetooth kulaklık bağlıyken komutu kulaklık mikrofonundan dinle */
    val headsetMic: Boolean = true,
    /** Kulaklık bağlıyken "Roza" kelimesini de kulaklıktan dinle (müzik çalmıyorken) */
    val headsetWake: Boolean = true,
    /** Müzik çalarken de kulaklıktan dinle (müzik telefon kalitesine düşer) */
    val headsetWakeMusic: Boolean = false,
    /** Şarkılar nerede çalsın: 0 = otomatik (ekran kapalı/kilitliyse ROZA içinde), 1 = hep ROZA içinde, 2 = hep YouTube uygulaması */
    val musicPlayer: Int = 0,
    /** "Uygulamalarım": iş türü → seçilen uygulama paketi (JSON: {"film":"com.x", "music":"youtube", …}) */
    val defaultApps: String = "",
) {
    val effectiveBaseUrl: String get() = aiBaseUrl.ifBlank { aiProvider.defaultBaseUrl }
    val effectiveModel: String get() = aiModel.ifBlank { aiProvider.defaultModel }
    val localeTag: String get() = when (language) { "en" -> "en-US"; "ru" -> "ru-RU"; else -> "tr-TR" }
}

class SettingsRepository(private val context: Context, scope: CoroutineScope) {
    private object K {
        val sensitivity = intPreferencesKey("sensitivity")
        val wakeVariants = stringPreferencesKey("wake_variants")
        val sayListening = booleanPreferencesKey("say_listening")
        val beepOnWake = booleanPreferencesKey("beep_on_wake")
        val ttsRate = floatPreferencesKey("tts_rate")
        val ttsPitch = floatPreferencesKey("tts_pitch")
        val ttsVoice = stringPreferencesKey("tts_voice")
        val ttsEngine = stringPreferencesKey("tts_engine")
        val ttsVolume = floatPreferencesKey("tts_volume")
        val sttMode = stringPreferencesKey("stt_mode")
        val language = stringPreferencesKey("language")
        val followUp = booleanPreferencesKey("follow_up")
        val bargeIn = booleanPreferencesKey("barge_in")
        val announceWa = booleanPreferencesKey("announce_wa")
        val readWaContent = booleanPreferencesKey("read_wa_content")
        val aiProvider = stringPreferencesKey("ai_provider")
        val aiBaseUrl = stringPreferencesKey("ai_base_url")
        val aiModel = stringPreferencesKey("ai_model")
        val defaultCity = stringPreferencesKey("default_city")
        val keepCpuAwake = booleanPreferencesKey("keep_cpu_awake")
        val saveConversations = booleanPreferencesKey("save_conversations")
        val memoryEnabled = booleanPreferencesKey("memory_enabled")
        val speakChat = booleanPreferencesKey("speak_chat")
        val noiseSuppression = booleanPreferencesKey("noise_suppression")
        val localFirst = booleanPreferencesKey("local_first")
        val onboardingDone = booleanPreferencesKey("onboarding_done")
        val youtubePackage = stringPreferencesKey("youtube_package")
        val keepWa = booleanPreferencesKey("keep_wa_history")
        val autoTr = booleanPreferencesKey("auto_translate_msgs")
        val localModel = stringPreferencesKey("local_model")
        val useOnDevice = booleanPreferencesKey("use_on_device_ai")
        val bootPrompt = booleanPreferencesKey("boot_prompt")
        val headsetMic = booleanPreferencesKey("headset_mic")
        val headsetWake = booleanPreferencesKey("headset_wake")
        val headsetWakeMusic = booleanPreferencesKey("headset_wake_music")
        val musicPlayer = intPreferencesKey("music_player")
        val defaultApps = stringPreferencesKey("default_apps")
    }

    val flow: Flow<AppSettings> = context.dataStore.data.map { p ->
        val d = AppSettings()
        AppSettings(
            sensitivity = p[K.sensitivity] ?: d.sensitivity,
            wakeVariants = p[K.wakeVariants] ?: d.wakeVariants,
            sayListening = p[K.sayListening] ?: d.sayListening,
            beepOnWake = p[K.beepOnWake] ?: d.beepOnWake,
            ttsRate = p[K.ttsRate] ?: d.ttsRate,
            ttsPitch = p[K.ttsPitch] ?: d.ttsPitch,
            ttsVoice = p[K.ttsVoice] ?: d.ttsVoice,
            ttsEngine = p[K.ttsEngine] ?: d.ttsEngine,
            ttsVolume = p[K.ttsVolume] ?: d.ttsVolume,
            sttMode = p[K.sttMode]?.let { runCatching { SttMode.valueOf(it) }.getOrNull() } ?: d.sttMode,
            language = p[K.language] ?: d.language,
            followUp = p[K.followUp] ?: d.followUp,
            bargeIn = p[K.bargeIn] ?: d.bargeIn,
            announceWhatsApp = p[K.announceWa] ?: d.announceWhatsApp,
            readWhatsAppContent = p[K.readWaContent] ?: d.readWhatsAppContent,
            aiProvider = p[K.aiProvider]?.let { runCatching { AiProviderType.valueOf(it) }.getOrNull() } ?: d.aiProvider,
            aiBaseUrl = p[K.aiBaseUrl] ?: d.aiBaseUrl,
            aiModel = p[K.aiModel] ?: d.aiModel,
            defaultCity = p[K.defaultCity] ?: d.defaultCity,
            keepCpuAwake = p[K.keepCpuAwake] ?: d.keepCpuAwake,
            saveConversations = p[K.saveConversations] ?: d.saveConversations,
            memoryEnabled = p[K.memoryEnabled] ?: d.memoryEnabled,
            speakChatReplies = p[K.speakChat] ?: d.speakChatReplies,
            noiseSuppression = p[K.noiseSuppression] ?: d.noiseSuppression,
            localFirst = p[K.localFirst] ?: d.localFirst,
            onboardingDone = p[K.onboardingDone] ?: d.onboardingDone,
            youtubePackage = p[K.youtubePackage] ?: d.youtubePackage,
            keepWhatsAppHistory = p[K.keepWa] ?: d.keepWhatsAppHistory,
            autoTranslateMessages = p[K.autoTr] ?: d.autoTranslateMessages,
            localModel = p[K.localModel] ?: d.localModel,
            useOnDeviceAi = p[K.useOnDevice] ?: d.useOnDeviceAi,
            bootPrompt = p[K.bootPrompt] ?: d.bootPrompt,
            headsetMic = p[K.headsetMic] ?: d.headsetMic,
            headsetWake = p[K.headsetWake] ?: d.headsetWake,
            headsetWakeMusic = p[K.headsetWakeMusic] ?: d.headsetWakeMusic,
            musicPlayer = p[K.musicPlayer] ?: d.musicPlayer,
            defaultApps = p[K.defaultApps] ?: d.defaultApps,
        )
    }

    val state: StateFlow<AppSettings> = flow.stateIn(scope, SharingStarted.Eagerly, AppSettings())

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        val n = transform(state.value)
        context.dataStore.edit { p ->
            p[K.sensitivity] = n.sensitivity
            p[K.wakeVariants] = n.wakeVariants
            p[K.sayListening] = n.sayListening
            p[K.beepOnWake] = n.beepOnWake
            p[K.ttsRate] = n.ttsRate
            p[K.ttsPitch] = n.ttsPitch
            p[K.ttsVoice] = n.ttsVoice
            p[K.ttsEngine] = n.ttsEngine
            p[K.ttsVolume] = n.ttsVolume
            p[K.sttMode] = n.sttMode.name
            p[K.language] = n.language
            p[K.followUp] = n.followUp
            p[K.bargeIn] = n.bargeIn
            p[K.announceWa] = n.announceWhatsApp
            p[K.readWaContent] = n.readWhatsAppContent
            p[K.aiProvider] = n.aiProvider.name
            p[K.aiBaseUrl] = n.aiBaseUrl
            p[K.aiModel] = n.aiModel
            p[K.defaultCity] = n.defaultCity
            p[K.keepCpuAwake] = n.keepCpuAwake
            p[K.saveConversations] = n.saveConversations
            p[K.memoryEnabled] = n.memoryEnabled
            p[K.speakChat] = n.speakChatReplies
            p[K.noiseSuppression] = n.noiseSuppression
            p[K.localFirst] = n.localFirst
            p[K.onboardingDone] = n.onboardingDone
            p[K.youtubePackage] = n.youtubePackage
            p[K.keepWa] = n.keepWhatsAppHistory
            p[K.autoTr] = n.autoTranslateMessages
            p[K.localModel] = n.localModel
            p[K.useOnDevice] = n.useOnDeviceAi
            p[K.bootPrompt] = n.bootPrompt
            p[K.headsetMic] = n.headsetMic
            p[K.headsetWake] = n.headsetWake
            p[K.headsetWakeMusic] = n.headsetWakeMusic
            p[K.musicPlayer] = n.musicPlayer
            p[K.defaultApps] = n.defaultApps
        }
    }
}
