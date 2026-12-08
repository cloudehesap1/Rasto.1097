package com.rasto.assistant.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rasto.assistant.RastoApp
import com.rasto.assistant.audio.AudioLevel
import com.rasto.assistant.audio.SttResult
import com.rasto.assistant.audio.WakeWordEngine
import com.rasto.assistant.core.AssistantState
import com.rasto.assistant.core.Net
import com.rasto.assistant.data.AppSettings
import com.rasto.assistant.data.MemoryFactEntity
import com.rasto.assistant.data.NoteEntity
import com.rasto.assistant.data.ReminderEntity
import com.rasto.assistant.data.RoutineEntity
import com.rasto.assistant.service.RastoVoiceService
import com.rasto.assistant.tools.ReminderScheduler
import com.rasto.assistant.whatsapp.WhatsAppStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val c = RastoApp.c

    val status = c.controller.status
    val serviceRunning = c.controller.serviceRunning
    val settings: StateFlow<AppSettings> = c.settings.state
    val level = AudioLevel.level
    val modelStatus = c.models.status
    val lastSources = c.controller.lastSources

    val messages = c.db.messages().recent(200).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val commands = c.db.commands().all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val facts = c.db.memory().all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val notes = c.db.notes().all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val reminders = c.db.reminders().all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val routines = c.db.routines().all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast
    fun consumeToast() { _toast.value = null }

    fun online() = Net.isOnline(getApplication())

    // ---------- servis ----------
    fun startService(listenNow: Boolean = false) {
        try { RastoVoiceService.start(getApplication(), listenNow) } catch (e: Exception) { _toast.value = "Servis başlatılamadı: ${e.message}" }
    }
    fun stopService() = RastoVoiceService.stop(getApplication())

    // ---------- sohbet ----------
    fun send(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val r = c.controller.process(text.trim(), fromVoice = false)
                if (settings.value.speakChatReplies) c.controller.speak(r.speech)
            } finally { _busy.value = false }
        }
    }

    private var listenJob: Job? = null
    /** Uygulama açıkken tek seferlik sesli komut. Servis çalışıyorsa servise devredilir. */
    fun listenOnce() {
        if (serviceRunning.value) { c.controller.requestManualListen(); return }
        if (listenJob?.isActive == true) return
        listenJob = viewModelScope.launch {
            _busy.value = true
            try {
                val r = if (online() || c.models.loadedModel() == null) c.androidStt.listen(7000) { c.controller.setHeard(it) }
                else c.offlineStt.listen(7000) { c.controller.setHeard(it) }
                val text = when (r) {
                    is SttResult.Text -> r.text
                    is SttResult.Error -> {
                        if (r.canFallback && c.models.ensureModel() != null) (c.offlineStt.listen(7000) { c.controller.setHeard(it) } as? SttResult.Text)?.text
                        else { _toast.value = r.message; null }
                    }
                    SttResult.NoSpeech -> null
                }
                if (text != null) {
                    val reply = c.controller.process(text, fromVoice = true)
                    c.controller.speak(reply.speech)
                }
            } finally { _busy.value = false }
        }
    }

    fun clearConversation() = viewModelScope.launch { c.db.messages().clear(); c.convo.clear() }
    fun clearHistory() = viewModelScope.launch { c.db.commands().clear() }

    // ---------- ayarlar ----------
    fun update(transform: (AppSettings) -> AppSettings) = viewModelScope.launch { c.settings.update(transform) }

    // ---------- wake word testi ----------
    private val _heard = MutableStateFlow("")
    val heard: StateFlow<String> = _heard
    private val _detections = MutableStateFlow(0)
    val detections: StateFlow<Int> = _detections
    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing
    private var testJob: Job? = null

    fun startWakeTest() {
        if (serviceRunning.value) { _toast.value = "Test için önce ROZA'yı durdur (mikrofon servis tarafından kullanılıyor)."; return }
        testJob?.cancel()
        _testing.value = true
        testJob = viewModelScope.launch {
            try {
                while (true) {
                    val s = settings.value
                    val variants = s.wakeVariants.split(',', '\n').map { it.trim() }.filter { it.isNotBlank() }
                    when (val ev = c.wake.awaitWake(s.sensitivity, variants, s.noiseSuppression, manual = { false }) { _heard.value = it }) {
                        is WakeWordEngine.Event.Wake -> { _detections.value++; _heard.value = "✓ ROZA algılandı" + if (ev.trailing.isNotBlank()) " → komut: ${ev.trailing}" else "" }
                        is WakeWordEngine.Event.Failed -> { _heard.value = "Hata: ${ev.reason}"; break }
                        else -> {}
                    }
                }
            } finally { _testing.value = false }
        }
    }

    fun stopWakeTest() { testJob?.cancel(); _testing.value = false }

    private val _learn = MutableStateFlow("")
    val learn: StateFlow<String> = _learn

    /**
     * "Sesimi öğret": kullanıcı 5 kez "Roza" der; telefondaki tanıyıcının SENİN sesinde bu kelimeyi
     * nasıl duyduğu kaydedilir ve uyandırma varyantlarına eklenir. Böylece alçak sesle de tanınır.
     */
    fun learnWakeWord() {
        if (_testing.value) return
        val wasRunning = serviceRunning.value
        testJob?.cancel()
        _testing.value = true
        testJob = viewModelScope.launch {
            try {
                if (wasRunning) { stopService(); kotlinx.coroutines.delay(1200) }
                if (c.models.ensureModel() == null) { _learn.value = "Ses modeli hazır değil."; return@launch }
                val heard = ArrayList<String>()
                for (i in 1..5) {
                    _learn.value = "$i / 5 — bip sesinden sonra normal sesle \"Roza\" de"
                    c.tts.beep(); kotlinx.coroutines.delay(350)
                    val r = c.offlineStt.listen(4000, 900) { _learn.value = "$i / 5 — duyulan: $it" }
                    if (r is com.rasto.assistant.audio.SttResult.Text) heard += r.text
                    kotlinx.coroutines.delay(400)
                }
                // Duyulanlardan "roza"ya karşılık gelen biçimleri çıkar (gerçek kelimeler "rıza", "razı" öğrenilmez: yanlış tetikler) (tek kelime ya da bitişik iki kelime)
                val cands = LinkedHashMap<String, Int>()
                for (h in heard) {
                    val w = com.rasto.assistant.core.text.TurkishText.normalize(h).split(' ').filter { it.isNotBlank() }
                    val forms = (w + w.zipWithNext { a, b -> "$a $b" }).filter { f ->
                        val j = com.rasto.assistant.core.text.TurkishText.asciiFold(f.replace(" ", ""))
                        j.length in 3..7 && j.first() in "rlh" && j !in com.rasto.assistant.wake.WakeMatcher.BLOCKLIST &&
                            f !in com.rasto.assistant.wake.WakeMatcher.WEAK && com.rasto.assistant.core.text.TurkishText.levenshtein(j, "roza") <= 3
                    }
                    forms.forEach { cands[it] = (cands[it] ?: 0) + 1 }
                }
                val learned = cands.entries.sortedByDescending { it.value }.take(4).map { it.key }
                learned.forEach { addVariant(it); if (it.contains(" ")) addVariant(it.replace(" ", "")) }
                _learn.value = if (learned.isEmpty()) "Seni net duyamadım (duyulan: ${heard.joinToString(", ").ifBlank { "hiçbir şey" }}). Telefona biraz daha yakın, normal sesle tekrar dene."
                else "Öğrendim ✓ Senin sesinde \"Roza\" böyle duyuluyor: ${learned.joinToString(", ")}. Artık bunları da tanıyacağım."
            } finally {
                _testing.value = false
                if (wasRunning) startService()
            }
        }
    }

    // ---------- ilk açılış: ses tanıtma (5 kez "Roza") ----------
    data class Enroll(
        val count: Int = 0,
        val message: String = "",
        val heard: String = "",
        val running: Boolean = false,
        val done: Boolean = false,
        val warn: Boolean = false,
        val learned: List<String> = emptyList(),
    )
    private val _enroll = MutableStateFlow(Enroll())
    val enroll: StateFlow<Enroll> = _enroll
    private var enrollJob: Job? = null

    fun startEnroll() {
        if (enrollJob?.isActive == true) return
        testJob?.cancel()
        enrollJob = viewModelScope.launch {
            val wasRunning = serviceRunning.value
            _enroll.value = Enroll(running = true, message = "Hazırlanıyor…")
            try {
                if (wasRunning) { stopService(); kotlinx.coroutines.delay(1200) }
                if (c.models.ensureModel() == null) {
                    _enroll.value = Enroll(message = "Ses tanıma modeli açılamadı. Bu adımı geçebilirsin; ROZA yine \"Roza\" kelimesini tanır.", warn = true)
                    return@launch
                }
                val accepted = ArrayList<String>()
                var tries = 0
                while (accepted.size < 5 && tries < 20) {
                    tries++
                    val n = accepted.size + 1
                    _enroll.value = _enroll.value.copy(count = accepted.size, running = true, warn = false,
                        message = "Bip sesinden sonra yalnızca \"Roza\" de ($n / 5)", heard = "")
                    c.tts.beep(); kotlinx.coroutines.delay(350)
                    val r = c.offlineStt.listen(4000, 900) { p -> _enroll.value = _enroll.value.copy(heard = p) }
                    val text = (r as? com.rasto.assistant.audio.SttResult.Text)?.text.orEmpty()
                    when (val v = com.rasto.assistant.wake.WakeEnroll.classify(text)) {
                        is com.rasto.assistant.wake.WakeEnroll.Verdict.Ok -> {
                            accepted += v.form
                            _enroll.value = _enroll.value.copy(count = accepted.size, heard = text, message = "Güzel ✓ (${accepted.size} / 5)")
                        }
                        com.rasto.assistant.wake.WakeEnroll.Verdict.Empty ->
                            _enroll.value = _enroll.value.copy(heard = "", warn = true, message = "Seni duyamadım. Telefona biraz yakın, normal sesle yalnızca \"Roza\" de.")
                        is com.rasto.assistant.wake.WakeEnroll.Verdict.Other ->
                            _enroll.value = _enroll.value.copy(heard = text, warn = true, message = "Başka bir şey söyledin. Lütfen yalnızca \"Roza\" de, başka kelime ekleme.")
                    }
                    kotlinx.coroutines.delay(if (_enroll.value.warn) 1800 else 700)
                }
                val learned = com.rasto.assistant.wake.WakeEnroll.learnable(accepted)
                learned.forEach { addVariant(it); if (it.contains(" ")) addVariant(it.replace(" ", "")) }
                getApplication<android.app.Application>().getSharedPreferences("rasto_setup", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("voice_enrolled", accepted.size >= 5).apply()
                _enroll.value = if (accepted.size >= 5) Enroll(count = 5, done = true, learned = learned, message = "Sesini öğrendim ✓ Artık \"Roza\" dediğinde seni daha iyi duyacağım.")
                else Enroll(count = accepted.size, warn = true, message = "Birkaç denemede net duyamadım. \"Tekrar dene\" diyebilir ya da bu adımı geçebilirsin.")
            } finally {
                if (_enroll.value.running) _enroll.value = _enroll.value.copy(running = false)
                if (wasRunning) startService()
            }
        }
    }

    fun cancelEnroll() { enrollJob?.cancel(); _enroll.value = _enroll.value.copy(running = false) }

    fun addVariant(word: String) = update { s ->
        val set = s.wakeVariants.split(',').map { it.trim() }.filter { it.isNotBlank() }.toMutableSet()
        set.add(word.trim().lowercase())
        s.copy(wakeVariants = set.joinToString(", "))
    }

    fun downloadModel() = viewModelScope.launch { c.models.download(); c.models.ensureModel() }
    fun prepareModel() = viewModelScope.launch { c.models.ensureModel() }

    // ---------- hafıza ----------
    fun addFact(text: String, category: String) = viewModelScope.launch { if (text.isNotBlank()) c.db.memory().insert(MemoryFactEntity(text = text.trim(), category = category)) }
    fun updateFact(f: MemoryFactEntity) = viewModelScope.launch { c.db.memory().update(f) }
    fun deleteFact(f: MemoryFactEntity) = viewModelScope.launch { c.db.memory().delete(f) }
    fun clearMemory() = viewModelScope.launch {
        c.db.memory().clear(); c.db.notes().clear()
        c.db.reminders().pending(0).forEach { ReminderScheduler.cancel(getApplication(), it.id) }
        c.db.reminders().clear(); c.convo.clear(); WhatsAppStore.clear()
        _toast.value = "Bütün hafıza silindi"
    }
    fun addNote(text: String) = viewModelScope.launch { if (text.isNotBlank()) c.db.notes().insert(NoteEntity(text = text.trim())) }
    fun updateNote(n: NoteEntity) = viewModelScope.launch { c.db.notes().update(n) }
    fun deleteNote(n: NoteEntity) = viewModelScope.launch { c.db.notes().delete(n) }
    fun deleteReminder(r: ReminderEntity) = viewModelScope.launch { ReminderScheduler.cancel(getApplication(), r.id); c.db.reminders().delete(r) }

    // ---------- rutinler ----------
    fun saveRoutine(r: RoutineEntity) = viewModelScope.launch { if (r.id == 0L) c.db.routines().insert(r) else c.db.routines().update(r) }
    fun deleteRoutine(r: RoutineEntity) = viewModelScope.launch { c.db.routines().delete(r) }

    // ---------- telefondaki yapay zekâ ----------
    val onDeviceStates = c.onDevice.states
    private val _localTest = MutableStateFlow<String?>(null)
    val localTest: StateFlow<String?> = _localTest
    fun downloadLocal(id: String) = c.onDevice.download(id)
    fun cancelLocal(id: String) = c.onDevice.cancel(id)
    fun directLocal(id: String) = c.onDevice.downloadDirect(id)
    fun deleteLocal(id: String) = c.onDevice.delete(id)
    fun testLocal() = viewModelScope.launch {
        val client = c.onDevice.client(com.rasto.assistant.ai.ondevice.OnDeviceAi.GEMMA)
        if (client == null) { _localTest.value = "Önce bir model indir."; return@launch }
        _localTest.value = "Model yükleniyor ve düşünüyor… (ilk seferde 10-30 sn sürebilir)"
        val t0 = System.currentTimeMillis()
        _localTest.value = try {
            val out = client.complete("Sen ROZA'sın, Türkçe konuşan bir asistansın. Kısa cevap ver.", listOf("user" to "Türkiye'nin başkenti neresidir? Tek cümleyle cevap ver."))
            "✓ ${(System.currentTimeMillis() - t0) / 1000} sn: $out"
        } catch (e: Throwable) { "Hata: ${e.message}" }
    }

    fun stateLabel(): String {
        val st = status.value
        return when {
            st.state == AssistantState.PROCESSING && st.detail.isNotBlank() -> st.detail
            else -> st.state.label
        }
    }
}
