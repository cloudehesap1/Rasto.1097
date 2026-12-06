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
class RastoTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val running = RastoApp.c.controller.serviceRunning.value
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "RASTO"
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
