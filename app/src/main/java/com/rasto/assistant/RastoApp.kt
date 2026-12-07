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
