package com.rasto.assistant.tools

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.rasto.assistant.core.ActivityLauncher
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private fun Context.granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

private fun openScreen(ctx: ToolContext, intent: Intent, okText: String): ToolResult {
    val o = ActivityLauncher.launch(ctx.app, intent)
    return if (o == ActivityLauncher.Outcome.NOT_FOUND) ToolResult.fail("Bu cihazda ilgili ayar ekranı bulunamadı.")
    else ToolResult.ok(okText + ActivityLauncher.suffix(o))
}

/** Fener durumunu sistemden dinler (başka uygulama açsa bile doğru durum). */
object TorchState {
    @Volatile var isOn: Boolean = false
        private set
    @Volatile var available: Boolean = true
    private var registered = false

    fun register(context: Context) {
        if (registered) return
        val cm = context.getSystemService(CameraManager::class.java) ?: return
        cm.registerTorchCallback(object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { isOn = enabled }
            override fun onTorchModeUnavailable(cameraId: String) { available = false }
        }, Handler(Looper.getMainLooper()))
        registered = true
    }
}

class FlashlightTool : Tool() {
    override val name = "flashlight"
    override val description = "El fenerini açar, kapatır veya durumunu söyler"
    override val params = listOf(Param("state", ParamType.STRING, "on/off/toggle/status", true, listOf("on", "off", "toggle", "status")))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val state = args.str("state") ?: "on"
        if (state == "status") return ToolResult.ok(if (TorchState.isOn) "El feneri şu an açık." else "El feneri kapalı.")
        val cm = ctx.app.getSystemService(CameraManager::class.java) ?: return ToolResult.fail("Kamera servisine ulaşılamadı.")
        val id = try {
            cm.cameraIdList.firstOrNull { cid ->
                val ch = cm.getCameraCharacteristics(cid)
                ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        } catch (e: Exception) { null } ?: return ToolResult.fail("Bu telefonda kullanılabilir bir fener bulunamadı.")
        val on = when (state) { "off" -> false; "toggle" -> !TorchState.isOn; else -> true }
        return try {
            cm.setTorchMode(id, on)
            ToolResult.ok(if (on) "El fenerini açtım." else "El fenerini kapattım.")
        } catch (e: Exception) {
            ToolResult.fail("Fener şu an kullanılamıyor; kamera başka bir uygulamada açık olabilir.")
        }
    }
}

class VolumeTool : Tool() {
    override val name = "volume"
    override val description = "Ses seviyesini değiştirir: up/down/set/max/min/mute/unmute/status. level yüzde (0-100)"
    override val params = listOf(
        Param("action", ParamType.STRING, "işlem", true, listOf("up", "down", "set", "max", "min", "mute", "unmute", "status")),
        Param("level", ParamType.INT, "yüzde 0-100 (set için)"),
        Param("stream", ParamType.STRING, "hangi ses", false, listOf("media", "ring", "alarm", "notification", "call")),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val am = ctx.app.getSystemService(AudioManager::class.java) ?: return ToolResult.fail("Ses servisine ulaşılamadı.")
        val (stream, label) = when (args.str("stream")) {
            "ring" -> AudioManager.STREAM_RING to "Zil sesi"
            "alarm" -> AudioManager.STREAM_ALARM to "Alarm sesi"
            "notification" -> AudioManager.STREAM_NOTIFICATION to "Bildirim sesi"
            "call" -> AudioManager.STREAM_VOICE_CALL to "Görüşme sesi"
            else -> AudioManager.STREAM_MUSIC to "Medya sesi"
        }
        val max = am.getStreamMaxVolume(stream)
        val min = if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(stream) else 0
        val cur = am.getStreamVolume(stream)
        fun pct(v: Int) = if (max == 0) 0 else (v * 100.0 / max).roundToInt()
        val flags = AudioManager.FLAG_SHOW_UI
        return try {
            when (args.str("action") ?: "status") {
                "status" -> ToolResult.ok("$label yüzde ${pct(cur)} seviyesinde.", info = true)
                "mute" -> {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, flags)
                    ToolResult.ok("$label kapatıldı.")
                }
                "unmute" -> {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, flags)
                    if (am.getStreamVolume(stream) == 0) am.setStreamVolume(stream, maxOf(min, max / 3), flags)
                    ToolResult.ok("$label açıldı, yüzde ${pct(am.getStreamVolume(stream))}.")
                }
                else -> {
                    val step = maxOf(1, (max * 0.15).roundToInt())
                    val target = when (args.str("action")) {
                        "set" -> ((args.int("level") ?: 50).coerceIn(0, 100) * max / 100.0).roundToInt()
                        "max" -> max
                        "min" -> maxOf(min, 1)
                        "down" -> cur - step
                        else -> cur + step
                    }.coerceIn(min, max)
                    if (am.isStreamMute(stream) && target > 0) am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                    am.setStreamVolume(stream, target, flags)
                    val now = am.getStreamVolume(stream)
                    if (now == cur && target != cur) ToolResult.fail("$label değiştirilemedi. Rahatsız Etmeyin modu açık olabilir.")
                    else ToolResult.ok("$label yüzde ${pct(now)} oldu.")
                }
            }
        } catch (e: SecurityException) {
            val i = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            ActivityLauncher.launch(ctx.app, i)
            ToolResult.fail("Rahatsız Etmeyin modu açıkken bu sesi değiştirmek için izin gerekiyor; ilgili ayarı açtım.")
        }
    }
}

class BrightnessTool : Tool() {
    override val name = "brightness"
    override val description = "Ekran parlaklığını ayarlar (yüzde) veya otomatik parlaklık ayarına yönlendirir"
    override val params = listOf(
        Param("action", ParamType.STRING, "işlem", true, listOf("up", "down", "set", "max", "min", "auto", "status")),
        Param("level", ParamType.INT, "yüzde 0-100"),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val cr = ctx.app.contentResolver
        val action = args.str("action") ?: "status"
        val cur = try { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) } catch (_: Exception) { 128 }
        val auto = try { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC } catch (_: Exception) { false }
        // Bazı Xiaomi cihazlarda üst sınır 255 yerine 2047 olabilir
        val max = if (cur > 255) 2047 else 255
        if (action == "status") {
            return ToolResult.ok("Parlaklık yaklaşık yüzde ${(cur * 100.0 / max).roundToInt()}${if (auto) ", otomatik parlaklık açık" else ""}.", info = true)
        }
        if (action == "auto") return openScreen(ctx, Intent(Settings.ACTION_DISPLAY_SETTINGS), "Otomatik parlaklık için ekran ayarlarını açtım.")
        if (!Settings.System.canWrite(ctx.app)) {
            val i = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.app.packageName}"))
            ActivityLauncher.launch(ctx.app, i)
            return ToolResult.fail("Parlaklığı değiştirmem için 'Sistem ayarlarını değiştirme' izni gerekiyor. İzin ekranını açtım.")
        }
        val step = (max * 0.15).roundToInt()
        val target = when (action) {
            "set" -> ((args.int("level") ?: 50).coerceIn(1, 100) * max / 100.0).roundToInt()
            "max" -> max
            "min" -> (max * 0.03).roundToInt()
            "down" -> cur - step
            else -> cur + step
        }.coerceIn(1, max)
        return try {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
            ToolResult.ok("Parlaklığı yüzde ${(target * 100.0 / max).roundToInt()} yaptım.")
        } catch (e: Exception) {
            ToolResult.fail("Parlaklık değiştirilemedi: ${e.message}")
        }
    }
}

class MediaControlTool : Tool() {
    override val name = "media_control"
    override val description = "Çalan medyayı kontrol eder"
    override val params = listOf(Param("action", ParamType.STRING, "işlem", true, listOf("play", "pause", "toggle", "next", "previous", "stop")))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val am = ctx.app.getSystemService(AudioManager::class.java) ?: return ToolResult.fail("Ses servisine ulaşılamadı.")
        val action = args.str("action") ?: "toggle"
        val code = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val wasActive = am.isMusicActive
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
        if (!wasActive && action in setOf("pause", "stop", "next", "previous")) {
            return ToolResult.ok("Komutu gönderdim ama şu an çalan bir medya görünmüyor.")
        }
        return ToolResult.ok(
            when (action) {
                "play" -> "Oynatıyorum."; "pause" -> "Duraklattım."; "next" -> "Sonrakine geçtim."
                "previous" -> "Öncekine döndüm."; "stop" -> "Durdurdum."; else -> "Tamam."
            }
        )
    }
}

class BluetoothTool : Tool() {
    override val name = "bluetooth"
    override val description = "Bluetooth durumunu, eşleşmiş cihazları söyler; açma/kapatmayı Android'in izin verdiği şekilde yapar"
    override val params = listOf(Param("action", ParamType.STRING, "işlem", true, listOf("on", "off", "status", "paired", "settings")))

    @SuppressLint("MissingPermission")
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val adapter: BluetoothAdapter = ctx.app.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return ToolResult.fail("Bu cihazda Bluetooth yok.")
        val connectPerm = Build.VERSION.SDK_INT < 31 || ctx.app.granted(Manifest.permission.BLUETOOTH_CONNECT)
        return when (args.str("action") ?: "status") {
            "status" -> {
                if (!adapter.isEnabled) return ToolResult.ok("Bluetooth kapalı.", info = true)
                if (!connectPerm) return ToolResult.ok("Bluetooth açık. Bağlı cihazları görebilmem için 'Yakındaki cihazlar' izni gerekiyor.", info = true)
                val audio = adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED ||
                    adapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED
                ToolResult.ok(if (audio) "Bluetooth açık ve bir ses cihazına bağlı." else "Bluetooth açık, bağlı bir ses cihazı yok.", info = true)
            }
            "paired" -> {
                if (!connectPerm) return ToolResult.fail("Eşleşmiş cihazları görmek için 'Yakındaki cihazlar' iznini İzinler ekranından vermelisin.")
                val names = try { adapter.bondedDevices?.mapNotNull { it.name } ?: emptyList() } catch (_: SecurityException) { emptyList() }
                if (names.isEmpty()) ToolResult.ok("Eşleşmiş Bluetooth cihazı yok.", info = true)
                else ToolResult.ok("Eşleşmiş cihazlar: ${names.joinToString(", ")}.", info = true)
            }
            "on" -> {
                if (adapter.isEnabled) return ToolResult.ok("Bluetooth zaten açık.")
                if (Build.VERSION.SDK_INT >= 33) {
                    if (!connectPerm) return openScreen(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Android doğrudan açmama izin vermiyor; Bluetooth ayarlarını açtım.")
                    openScreen(ctx, Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), "Android'in Bluetooth açma onay penceresini açtım, onaylaman yeterli.")
                } else {
                    @Suppress("DEPRECATION")
                    val ok = try { adapter.enable() } catch (_: SecurityException) { false }
                    if (ok) ToolResult.ok("Bluetooth'u açıyorum.") else openScreen(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth ayarlarını açtım.")
                }
            }
            "off" -> {
                if (!adapter.isEnabled) return ToolResult.ok("Bluetooth zaten kapalı.")
                if (Build.VERSION.SDK_INT >= 33) {
                    openScreen(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Android uygulamaların Bluetooth'u kapatmasına izin vermiyor; Bluetooth ayarlarını açtım.")
                } else {
                    @Suppress("DEPRECATION")
                    val ok = try { adapter.disable() } catch (_: SecurityException) { false }
                    if (ok) ToolResult.ok("Bluetooth'u kapatıyorum.") else openScreen(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth ayarlarını açtım.")
                }
            }
            else -> openScreen(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth ayarlarını açtım.")
        }
    }
}

private fun networkSummary(context: Context): String {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return "Bağlantı bilgisi alınamadı."
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "İnternet bağlantısı yok."
    val type = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobil veri"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "kablolu ağ"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> "bir ağ"
    }
    val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    return if (validated) "İnternete $type üzerinden bağlısın." else "$type bağlı ama internet erişimi doğrulanamadı."
}

private fun wifiPanel() = if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_WIFI) else Intent(Settings.ACTION_WIFI_SETTINGS)

class WifiTool : Tool() {
    override val name = "wifi"
    override val description = "Wi-Fi durumunu söyler veya Wi-Fi panelini açar (Android 10+ doğrudan açıp kapatmaya izin vermez)"
    override val params = listOf(Param("action", ParamType.STRING, "işlem", true, listOf("on", "off", "status", "settings")))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val wm = ctx.app.applicationContext.getSystemService(WifiManager::class.java)
        val enabled = wm?.isWifiEnabled == true
        return when (args.str("action") ?: "status") {
            "status" -> ToolResult.ok((if (enabled) "Wi-Fi açık. " else "Wi-Fi kapalı. ") + networkSummary(ctx.app), info = true)
            "on" -> if (enabled) ToolResult.ok("Wi-Fi zaten açık. " + networkSummary(ctx.app))
                else openScreen(ctx, wifiPanel(), "Android bunu doğrudan yapmama izin vermiyor; Wi-Fi panelini açtım, tek dokunuşla açabilirsin.")
            "off" -> if (!enabled) ToolResult.ok("Wi-Fi zaten kapalı.")
                else openScreen(ctx, wifiPanel(), "Wi-Fi panelini açtım, oradan kapatabilirsin.")
            else -> openScreen(ctx, Intent(Settings.ACTION_WIFI_SETTINGS), "Wi-Fi ayarlarını açtım.")
        }
    }
}

class MobileDataTool : Tool() {
    override val name = "mobile_data"
    override val description = "Mobil veri/bağlantı durumunu söyler veya internet panelini açar"
    override val params = listOf(Param("action", ParamType.STRING, "işlem", true, listOf("status", "settings")))
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult =
        if (args.str("action") == "status") ToolResult.ok(networkSummary(ctx.app), info = true)
        else openScreen(ctx, if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIRELESS_SETTINGS), "İnternet bağlantı panelini açtım.")
}

class AirplaneModeTool : Tool() {
    override val name = "airplane_mode"
    override val description = "Uçak modu durumunu söyler veya ayarını açar (uygulamalar uçak modunu değiştiremez)"
    override val params = listOf(Param("action", ParamType.STRING, "işlem", true, listOf("status", "settings")))
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val on = Settings.Global.getInt(ctx.app.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        return if (args.str("action") == "status") ToolResult.ok(if (on) "Uçak modu açık." else "Uçak modu kapalı.", info = true)
        else openScreen(ctx, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS), "Uçak modu şu an ${if (on) "açık" else "kapalı"}. Android değiştirmeme izin vermediği için ilgili ayarı açtım.")
    }
}

class OpenSettingsTool : Tool() {
    override val name = "open_settings"
    override val description = "Belirli bir sistem ayar ekranını açar"
    override val params = listOf(
        Param(
            "page", ParamType.STRING, "sayfa", true,
            listOf("main", "display", "rotation", "timeout", "battery_saver", "battery_usage", "storage", "sound", "location", "notifications", "apps", "accessibility", "default_apps", "nfc", "hotspot", "dnd", "bluetooth", "wifi", "date")
        )
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val (action, label) = when (args.str("page")) {
            "display", "rotation", "timeout" -> Settings.ACTION_DISPLAY_SETTINGS to "Ekran ayarlarını"
            "battery_saver" -> Settings.ACTION_BATTERY_SAVER_SETTINGS to "Pil tasarrufu ayarlarını"
            "battery_usage" -> Intent.ACTION_POWER_USAGE_SUMMARY to "Pil kullanımı ekranını"
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS to "Depolama ayarlarını"
            "sound" -> Settings.ACTION_SOUND_SETTINGS to "Ses ayarlarını"
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS to "Konum ayarlarını"
            "notifications" -> Settings.ACTION_APP_NOTIFICATION_SETTINGS to "Bildirim ayarlarını"
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS to "Uygulama ayarlarını"
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS to "Erişilebilirlik ayarlarını"
            "default_apps" -> Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS to "Varsayılan uygulamalar ayarını"
            "nfc" -> Settings.ACTION_NFC_SETTINGS to "NFC ayarlarını"
            "hotspot" -> Settings.ACTION_WIRELESS_SETTINGS to "Kablosuz ve ağ ayarlarını"
            "dnd" -> Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS to "Rahatsız Etmeyin ayarlarını"
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth ayarlarını"
            "wifi" -> Settings.ACTION_WIFI_SETTINGS to "Wi-Fi ayarlarını"
            "date" -> Settings.ACTION_DATE_SETTINGS to "Tarih ve saat ayarlarını"
            else -> Settings.ACTION_SETTINGS to "Ayarları"
        }
        val intent = Intent(action)
        if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) intent.putExtra(Settings.EXTRA_APP_PACKAGE, ctx.app.packageName)
        val o = ActivityLauncher.launch(ctx.app, intent)
        if (o == ActivityLauncher.Outcome.NOT_FOUND) {
            return openScreen(ctx, Intent(Settings.ACTION_SETTINGS), "Bu ayar sayfası cihazında yok; genel ayarları açtım.")
        }
        return ToolResult.ok("$label açtım." + ActivityLauncher.suffix(o))
    }
}

class BatteryTool : Tool() {
    override val name = "battery_info"
    override val description = "Pil yüzdesi, şarj durumu, sağlık, sıcaklık ve pil tasarrufu bilgisi"
    override val params = listOf(Param("detail", ParamType.STRING, "ayrıntı", false, listOf("level", "health", "usage")))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val bm = ctx.app.getSystemService(BatteryManager::class.java)
        val st = ctx.app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            ?: st?.let { (it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100) / maxOf(1, it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)) } ?: -1
        val status = st?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = st?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val temp = (st?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val health = when (st?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "iyi"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "aşırı ısınmış"
            BatteryManager.BATTERY_HEALTH_DEAD -> "bozuk"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "aşırı voltaj"
            BatteryManager.BATTERY_HEALTH_COLD -> "soğuk"
            else -> "bilinmiyor"
        }
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val how = when (plugged) { BatteryManager.BATTERY_PLUGGED_AC -> "adaptörle"; BatteryManager.BATTERY_PLUGGED_USB -> "USB ile"; BatteryManager.BATTERY_PLUGGED_WIRELESS -> "kablosuz"; else -> "" }
        val saver = ctx.app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        val sb = StringBuilder("Pil yüzde $level.")
        if (charging) {
            sb.append(" $how şarj oluyor.".replace("  ", " "))
            if (Build.VERSION.SDK_INT >= 28) bm?.computeChargeTimeRemaining()?.takeIf { it > 0 }?.let { sb.append(" Tahmini dolma süresi ${it / 60000} dakika.") }
        } else sb.append(" Şarjda değil.")
        if (saver) sb.append(" Pil tasarrufu açık.")
        when (args.str("detail")) {
            "health" -> sb.append(" Pil sağlığı $health, sıcaklık $temp derece.")
            "usage" -> {
                sb.append(" Android, uygulama bazlı pil tüketimini yalnızca sistem ekranında gösterir; pil kullanımı ekranını açıyorum.")
                ActivityLauncher.launch(ctx.app, Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
            }
        }
        return ToolResult.ok(sb.toString(), info = true)
    }
}

class StorageTool : Tool() {
    override val name = "storage_info"
    override val description = "Toplam, kullanılan ve boş depolama alanını söyler"
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val s = StatFs(Environment.getDataDirectory().path)
        val total = s.totalBytes / 1e9
        val free = s.availableBytes / 1e9
        val used = total - free
        return ToolResult.ok(
            String.format(Locale("tr", "TR"), "Toplam %.0f GB alanın %.1f GB'ı kullanılıyor, %.1f GB boş.", total, used, free),
            info = true
        )
    }
}

class SystemInfoTool : Tool() {
    override val name = "system_info"
    override val description = "Android sürümü, model, RAM, internet, ekran, ses ve bildirim durumu"
    override val params = listOf(Param("topic", ParamType.STRING, "konu", false, listOf("all", "android", "model", "ram", "network", "screen", "sound", "notifications")))

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val am = ctx.app.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val ram = String.format(Locale("tr", "TR"), "RAM: toplam %.1f GB, kullanılabilir %.1f GB.", mi.totalMem / 1073741824.0, mi.availMem / 1073741824.0)
        val android = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})."
        val model = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}."
        val screen = if (ctx.app.getSystemService(PowerManager::class.java)?.isInteractive == true) "Ekran açık." else "Ekran kapalı."
        val audio = ctx.app.getSystemService(AudioManager::class.java)
        val sound = when (audio?.ringerMode) { AudioManager.RINGER_MODE_SILENT -> "Telefon sessizde."; AudioManager.RINGER_MODE_VIBRATE -> "Telefon titreşimde."; else -> "Zil sesi açık." }
        val nm = ctx.app.getSystemService(NotificationManager::class.java)
        val dnd = nm?.currentInterruptionFilter?.let { it != NotificationManager.INTERRUPTION_FILTER_ALL } == true
        val notif = if (dnd) "Rahatsız Etmeyin açık." else "Bildirimler normal."
        val text = when (args.str("topic") ?: "all") {
            "android" -> "Telefonunda $android"
            "model" -> "Cihaz: $model"
            "ram" -> ram
            "network" -> networkSummary(ctx.app)
            "screen" -> screen
            "sound" -> sound
            "notifications" -> notif
            else -> "Cihaz: $model $android $ram ${networkSummary(ctx.app)} $sound $notif"
        }
        return ToolResult.ok(text, info = true)
    }
}

class TimeDateTool : Tool() {
    override val name = "time_date"
    override val description = "Şu anki saat, tarih ya da gün"
    override val params = listOf(Param("what", ParamType.STRING, "ne", false, listOf("time", "date", "day")))
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val now = LocalDateTime.now()
        val tr = Locale("tr", "TR")
        return when (args.str("what") ?: "time") {
            "time" -> ToolResult.ok("Saat ${now.format(DateTimeFormatter.ofPattern("HH:mm", tr))}.", info = true)
            else -> ToolResult.ok("Bugün ${now.format(DateTimeFormatter.ofPattern("d MMMM yyyy EEEE", tr))}.", info = true)
        }
    }
}

/** Sadece konuşma: yapay zekâ/yerel sohbet cevabı. */
class SayTool : Tool() {
    override val name = "say"
    override val description = "Kullanıcıya yalnızca sözlü cevap verir"
    override val params = listOf(Param("text", ParamType.STRING, "söylenecek metin", true))
    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult = ToolResult.ok(args.str("text") ?: "")
}

/** Telefon modları: koyu tema, gece ışığı, sessiz, titreşim, normal, rahatsız etmeyin. */
class PhoneModeTool : Tool() {
    override val name = "phone_mode"
    override val description = "Telefon modunu değiştirir: dark (koyu/gece teması), night_light (göz koruma/okuma modu), silent, vibrate, normal, dnd (rahatsız etmeyin)"
    override val params = listOf(
        Param("mode", ParamType.STRING, "mod", true, listOf("dark", "night_light", "silent", "vibrate", "normal", "dnd", "unknown")),
        Param("on", ParamType.BOOL, "aç (true) / kapat (false)"),
        Param("name", ParamType.STRING, "bilinmeyen modun adı"),
    )

    override suspend fun run(ctx: ToolContext, args: ToolArgs): ToolResult {
        val on = args.values["on"] as? Boolean ?: true
        val app = ctx.app
        return when (args.str("mode")) {
            "dark" -> {
                val um = app.getSystemService(android.app.UiModeManager::class.java)
                val want = if (on) android.app.UiModeManager.MODE_NIGHT_YES else android.app.UiModeManager.MODE_NIGHT_NO
                try { um?.nightMode = want } catch (_: Exception) { }
                if (um?.nightMode == want) ToolResult.ok(if (on) "Koyu temayı açtım." else "Koyu temayı kapattım.")
                else openScreen(ctx, Intent(Settings.ACTION_DISPLAY_SETTINGS), "Android, uygulamaların koyu temayı doğrudan değiştirmesine izin vermiyor; ekran ayarlarını açtım, \"Koyu mod\" anahtarına dokunman yeterli.")
            }
            "night_light" -> openScreen(ctx, Intent(Settings.ACTION_DISPLAY_SETTINGS), "Göz koruma / okuma modu için ekran ayarlarını açtım.")
            "silent", "vibrate", "normal" -> {
                val am = app.getSystemService(AudioManager::class.java) ?: return ToolResult.fail("Ses servisine ulaşılamadı.")
                val mode = when (args.str("mode")) { "silent" -> AudioManager.RINGER_MODE_SILENT; "vibrate" -> AudioManager.RINGER_MODE_VIBRATE; else -> AudioManager.RINGER_MODE_NORMAL }
                try {
                    am.ringerMode = if (!on && args.str("mode") != "normal") AudioManager.RINGER_MODE_NORMAL else mode
                    ToolResult.ok(when (am.ringerMode) { AudioManager.RINGER_MODE_SILENT -> "Telefon sessize alındı."; AudioManager.RINGER_MODE_VIBRATE -> "Telefon titreşime alındı."; else -> "Telefon normal (sesli) moda alındı." })
                } catch (e: SecurityException) {
                    ActivityLauncher.launch(app, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    ToolResult.fail("Bunun için RASTO'ya Rahatsız Etmeyin erişimi vermelisin; izin ekranını açtım.")
                }
            }
            "dnd" -> {
                val nm = app.getSystemService(NotificationManager::class.java)
                if (nm?.isNotificationPolicyAccessGranted != true) {
                    ActivityLauncher.launch(app, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    return ToolResult.fail("Rahatsız Etmeyin modunu değiştirmem için erişim izni gerekiyor; izin ekranını açtım.")
                }
                nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
                ToolResult.ok(if (on) "Rahatsız Etmeyin modunu açtım." else "Rahatsız Etmeyin modunu kapattım.")
            }
            else -> openScreen(ctx, Intent(Settings.ACTION_SETTINGS), "\"${args.str("name") ?: "Bu"}\" modunu doğrudan açamıyorum; ayarları açtım.")
        }
    }
}
