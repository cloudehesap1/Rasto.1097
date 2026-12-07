package com.rasto.assistant.service

import android.content.ComponentName
import android.service.quicksettings.TileService
import com.rasto.assistant.AppContainer
import com.rasto.assistant.ai.AgentReply
import com.rasto.assistant.audio.TtsEngine
import com.rasto.assistant.core.AssistantState
import com.rasto.assistant.core.AssistantStatus
import com.rasto.assistant.data.MessageEntity
import com.rasto.assistant.tools.Source
import com.rasto.assistant.whatsapp.WhatsAppStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/** Arayüz, servis ve kutucuk arasında tek doğruluk kaynağı. */
class AssistantController(private val c: AppContainer) {
    private val _status = MutableStateFlow(AssistantStatus())
    val status: StateFlow<AssistantStatus> = _status

    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning

    private val _lastSources = MutableStateFlow<List<Source>>(emptyList())
    val lastSources: StateFlow<List<Source>> = _lastSources

    private val manual = AtomicBoolean(false)
    private val announcements = ConcurrentLinkedQueue<String>()
    @Volatile var disableRequested = false
    @Volatile private var lastReply = ""

    /** Durum değişince servis bildirimini günceller. */
    @Volatile var onChange: (() -> Unit)? = null

    fun setState(state: AssistantState, detail: String = "") {
        _status.update { it.copy(state = state, detail = detail) }
        onChange?.invoke()
    }

    fun setHeard(text: String) = _status.update { it.copy(lastHeard = text) }
    fun setReply(text: String) = _status.update { it.copy(lastReply = text) }
    fun setWakeReady(ready: Boolean) = _status.update { it.copy(wakeReady = ready) }
    fun setPausedForCall(p: Boolean) = _status.update { it.copy(pausedForCall = p) }

    fun setServiceRunning(running: Boolean) {
        _serviceRunning.value = running
        if (!running) {
            _status.update { AssistantStatus(state = AssistantState.DISABLED, lastHeard = it.lastHeard, lastReply = it.lastReply) }
            disableRequested = false
            manual.set(false)
            announcements.clear()
        }
        try {
            TileService.requestListeningState(c.app, ComponentName(c.app, RastoTileService::class.java))
        } catch (_: Exception) { }
    }

    fun requestManualListen() { manual.set(true) }
    fun consumeManual(): Boolean = manual.getAndSet(false)
    fun hasInterrupt(): Boolean = manual.get() || announcements.isNotEmpty()
    fun pollAnnouncement(): String? = announcements.poll()

    fun requestDisable() { if (_serviceRunning.value) disableRequested = true }
    fun lastSpokenReply() = lastReply

    /** Metin komutunu işler (sesli ya da sohbet ekranından). */
    suspend fun process(text: String, fromVoice: Boolean): AgentReply {
        val s = c.settings.state.value
        c.convo.add("user", text)
        if (s.saveConversations) try { c.db.messages().insert(MessageEntity(role = "user", text = text)) } catch (_: Exception) { }
        val r = c.agent.handle(text)
        c.convo.add("assistant", r.speech)
        lastReply = r.speech
        setReply(r.speech)
        _lastSources.value = r.sources
        if (s.saveConversations) try {
            c.db.messages().insert(
                MessageEntity(role = "assistant", text = r.speech, sources = r.sources.takeIf { it.isNotEmpty() }?.joinToString("\n") { "${it.title}|${it.url}" })
            )
        } catch (_: Exception) { }
        return r
    }

    fun applyTtsConfig() {
        val s = c.settings.state.value
        c.tts.config = TtsEngine.Config(s.ttsRate, s.ttsPitch, s.ttsVoice, s.ttsVolume, s.localeTag, s.ttsEngine)
    }

    suspend fun speak(text: String): Boolean {
        applyTtsConfig()
        return c.tts.speak(text)
    }

    fun stopSpeaking() = c.tts.stop()

    fun onWhatsAppMessage(m: WhatsAppStore.Message) {
        val s = c.settings.state.value
        if (!_serviceRunning.value || !s.announceWhatsApp) return
        val st = _status.value.state
        if (st == AssistantState.LISTENING || st == AssistantState.PROCESSING) return
        val who = if (m.group != null) "${m.group} grubunda ${m.sender}" else m.sender
        announcements.add(if (s.readWhatsAppContent) "$who WhatsApp'tan yazdı: ${m.text}" else "$who kişisinden yeni WhatsApp mesajı var.")
        while (announcements.size > 3) announcements.poll()
    }
}
