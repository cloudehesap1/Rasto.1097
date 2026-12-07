package com.rasto.assistant

import android.app.Application
import com.rasto.assistant.core.AppVisibility
import com.rasto.assistant.core.Notifications
import com.rasto.assistant.tools.ReminderScheduler
import com.rasto.assistant.tools.TorchState
import com.rasto.assistant.whatsapp.WhatsAppStore
import kotlinx.coroutines.launch

class RastoApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        container = AppContainer(this)
        registerActivityLifecycleCallbacks(AppVisibility)
        Notifications.createChannels(this)
        try { TorchState.register(this) } catch (_: Exception) { }
        // TTS motoru ana iş parçacığında bağlanır
        try { container.tts } catch (_: Exception) { }
        WhatsAppStore.init(this)
        try { container.onDevice.resumeWatching() } catch (_: Exception) { }
        container.scope.launch { container.settings.flow.collect { WhatsAppStore.keepHistory = it.keepWhatsAppHistory } }
        WhatsAppStore.onNewMessage = { m -> container.controller.onWhatsAppMessage(m) }
        if (WhatsAppStore.listenerEnabled(this)) com.rasto.assistant.service.RastoNotificationListener.rebind(this)
        container.scope.launch {
            try {
                val prefs = getSharedPreferences("rasto_seed", MODE_PRIVATE)
                if (!prefs.getBoolean("routines_v1", false)) {
                    val dao = container.db.routines()
                    dao.insert(com.rasto.assistant.data.RoutineEntity(name = "İşe gidiyorum", trigger = "işe gidiyorum", commands = "bugün hava nasıl\nbugün neler var"))
                    dao.insert(com.rasto.assistant.data.RoutineEntity(name = "İyi geceler", trigger = "iyi geceler", commands = "sıradaki alarm ne zaman\nsesi yüzde 20 yap\nyarın neler var"))
                    dao.insert(com.rasto.assistant.data.RoutineEntity(name = "Günaydın", trigger = "günaydın", commands = "saat kaç\nbugün hava nasıl\nbugün neler var"))
                    prefs.edit().putBoolean("routines_v1", true).apply()
                }
            } catch (_: Exception) { }
            // Uyandırma kelimesi RASTO → ROZA oldu: "Sesimi öğret" ile öğrenilmiş eski "rasto" biçimleri
            // yeni kelimeyi tanımaya yaramaz, yanlış tetiklemeye yol açar → bir kez temizlenir
            try {
                val prefs = getSharedPreferences("rasto_seed", MODE_PRIVATE)
                if (prefs.getString("wake_word", "rasto") != "roza") {
                    container.settings.update { it.copy(wakeVariants = "") }
                    prefs.edit().putString("wake_word", "roza").apply()
                }
            } catch (_: Exception) { }
            try {
                container.db.reminders().pending(System.currentTimeMillis()).forEach { ReminderScheduler.schedule(this@RastoApp, it) }
            } catch (_: Exception) { }
        }
    }

    companion object {
        lateinit var instance: RastoApp
            private set
        val c: AppContainer get() = instance.container
    }
}
