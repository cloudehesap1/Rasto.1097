package com.rasto.assistant.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.rasto.assistant.R
import com.rasto.assistant.RastoApp
import com.rasto.assistant.TileTrampolineActivity

/**
 * Hızlı ayarlar paneli kutucuğu. Gerçek servis durumunu gösterir: servis çökerse/kapanırsa kutucuk kapalı görünür.
 * Açma işlemi görünür bir ekran (trampolin) üzerinden yapılır; Android 14+ mikrofon servisi kuralı bunu gerektirir.
 */
/** ROZA kutucuğunu bildirim çubuğuna (hızlı ayarlar paneline) ekleme. */
object QuickTile {
    private const val PREFS = "rasto_setup"
    fun added(c: android.content.Context) = c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getBoolean("tile_added", false)
    fun setAdded(c: android.content.Context, v: Boolean) = c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putBoolean("tile_added", v).apply()
    /** Android 13+ telefonda doğrudan ekleme penceresi açar; daha eskilerde false döner (elle eklenir). */
    val canAsk: Boolean get() = Build.VERSION.SDK_INT >= 33

    /** onResult: true = eklendi / zaten vardı, false = eklenmedi, null = bu telefonda sorulamıyor */
    fun request(c: android.content.Context, onResult: (Boolean?) -> Unit) {
        if (Build.VERSION.SDK_INT < 33) { onResult(null); return }
        try {
            val sbm = c.getSystemService(android.app.StatusBarManager::class.java) ?: run { onResult(null); return }
            sbm.requestAddTileService(
                android.content.ComponentName(c, RastoTileService::class.java), "ROZA",
                Icon.createWithResource(c, R.drawable.ic_tile), c.mainExecutor
            ) { code ->
                val ok = code == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                    code == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                if (ok) setAdded(c, true)
                onResult(if (code < 0) null else ok)
            }
        } catch (_: Exception) { onResult(null) }
    }
}

class RastoTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        QuickTile.setAdded(this, true)
        refresh()
    }

    override fun onTileRemoved() {
        super.onTileRemoved()
        QuickTile.setAdded(this, false)
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val running = RastoApp.c.controller.serviceRunning.value
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "ROZA"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (running) "Dinliyor" else "Kapalı"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val running = RastoApp.c.controller.serviceRunning.value
        if (running) {
            RastoVoiceService.stop(this)
            RastoApp.c.controller.setServiceRunning(false)
            refresh()
            return
        }
        val launch = {
            val intent = Intent(this, TileTrampolineActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
        if (isLocked) unlockAndRun { launch() } else launch()
    }
}
