package com.rasto.assistant.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.delay

/**
 * Bluetooth kulaklık mikrofonunu YALNIZCA komut dinlenirken açar.
 *
 * Klasik Bluetooth'ta müzik (A2DP, yüksek kalite) ile kulaklık mikrofonu (HFP/SCO, telefon kalitesi)
 * aynı anda çalışamaz. Bu yüzden: müzik normal kalitede çalar; "Rasto" duyulunca müzik zaten duraklatılır,
 * kulaklık mikrofonu birkaç saniyeliğine açılır, komut dinlenir, mikrofon kapatılır ve müzik
 * normal kalitede devam eder.
 */
object HeadsetMic {
    @Volatile private var active = false
    private var oldMode = AudioManager.MODE_NORMAL

    /** Bluetooth kulaklık bağlı ve mikrofonu kullanılabilir mi */
    fun available(context: Context): Boolean {
        val am = context.getSystemService(AudioManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 31) am.availableCommunicationDevices.any { isBt(it) }
        else am.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO } || am.isBluetoothScoAvailableOffCall
    }

    private fun isBt(d: AudioDeviceInfo) = d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
        (Build.VERSION.SDK_INT >= 31 && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    /** Kulaklık mikrofonunu açar; açıldıysa true. En fazla ~2,5 sn bekler. */
    suspend fun start(context: Context): Boolean {
        val am = context.getSystemService(AudioManager::class.java) ?: return false
        if (active) return true
        return try {
            oldMode = am.mode
            if (Build.VERSION.SDK_INT >= 31) {
                val dev = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                    ?: am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                    ?: return false
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                if (!am.setCommunicationDevice(dev)) { am.mode = oldMode; return false }
                active = true
                // Bağlantının kurulmasını bekle
                for (i in 0 until 25) {
                    if (am.communicationDevice?.let { isBt(it) } == true) { delay(250); return true }
                    delay(100)
                }
                true
            } else {
                @Suppress("DEPRECATION")
                run {
                    if (!am.isBluetoothScoAvailableOffCall) return false
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    am.startBluetoothSco()
                    am.isBluetoothScoOn = true
                    active = true
                    for (i in 0 until 25) {
                        val st = context.registerReceiver(null as BroadcastReceiver?, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
                            ?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                        if (st == AudioManager.SCO_AUDIO_STATE_CONNECTED) { delay(250); return true }
                        delay(100)
                    }
                    true
                }
            }
        } catch (_: Exception) {
            stop(context); false
        }
    }

    /** Kulaklık mikrofonunu kapatır, müzik yüksek kaliteye döner. */
    fun stop(context: Context) {
        if (!active) return
        active = false
        val am = context.getSystemService(AudioManager::class.java) ?: return
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else {
                @Suppress("DEPRECATION")
                run { am.isBluetoothScoOn = false; am.stopBluetoothSco() }
            }
        } catch (_: Exception) { }
        // Yalnızca modu biz değiştirdiysek geri al (gelen arama sırasında telefonun modunu bozma)
        try { if (am.mode == AudioManager.MODE_IN_COMMUNICATION) am.mode = if (oldMode == AudioManager.MODE_IN_COMMUNICATION) AudioManager.MODE_NORMAL else oldMode } catch (_: Exception) { }
    }

    val isActive: Boolean get() = active

    /**
     * Mikrofonu kapatır ve ses yolu kulaklığın müzik moduna tamamen dönene kadar bekler.
     * Beklemeden konuşursak ses geçiş sırasında kesik kesik / takılarak duyulur.
     */
    suspend fun stopAndSettle(context: Context) {
        if (!active) return
        stop(context)
        val am = context.getSystemService(AudioManager::class.java) ?: return
        for (i in 0 until 15) {
            val stillBt = if (Build.VERSION.SDK_INT >= 31) am.communicationDevice?.let { isBt(it) } == true
            else am.isBluetoothScoOn
            if (!stillBt && am.mode != AudioManager.MODE_IN_COMMUNICATION) break
            delay(100)
        }
        delay(450)
    }

    /** Kayıt cihazını kulaklık mikrofonuna yönlendirmek için giriş cihazı */
    fun inputDevice(context: Context): AudioDeviceInfo? {
        if (!active) return null
        val am = context.getSystemService(AudioManager::class.java) ?: return null
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }
}
