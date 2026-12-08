package com.rasto.assistant.ui.screens

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.rasto.assistant.R
import com.rasto.assistant.service.RastoTileService
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.SectionCard
import com.rasto.assistant.ui.components.SectionTitle
import com.rasto.assistant.ui.theme.RastoColors
import com.rasto.assistant.whatsapp.WhatsAppStore

private data class PermItem(
    val title: String,
    val why: String,
    val granted: (Context) -> Boolean,
    val runtime: List<String> = emptyList(),
    val intent: ((Context) -> Intent)? = null,
    val required: Boolean = false,
)

private fun Context.has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
private fun pkgUri(c: Context) = Uri.parse("package:${c.packageName}")

private fun items(): List<PermItem> = buildList {
    add(PermItem("Mikrofon", "Uyandırma kelimesi ve sesli komutlar için. Zorunlu.", { it.has(Manifest.permission.RECORD_AUDIO) }, listOf(Manifest.permission.RECORD_AUDIO), required = true))
    if (Build.VERSION.SDK_INT >= 33) add(PermItem("Bildirimler", "Servis bildirimi, hatırlatıcılar. Android 13+ için zorunlu.", { it.has(Manifest.permission.POST_NOTIFICATIONS) }, listOf(Manifest.permission.POST_NOTIFICATIONS), required = true))
    add(PermItem("Kamera", "\"10 saniye sonra selfie çek\", \"fotoğraf çek\", \"video kaydına başla\" için. Yalnızca sen isteyince açılır.", { it.has(Manifest.permission.CAMERA) }, listOf(Manifest.permission.CAMERA)))
    add(PermItem("Kişiler", "\"Annemi ara\", \"Ahmet'in numarası ne\" için.", { it.has(Manifest.permission.READ_CONTACTS) }, listOf(Manifest.permission.READ_CONTACTS)))
    add(PermItem("Telefon araması", "Onay ekranı olmadan doğrudan arama başlatmak için.", { it.has(Manifest.permission.CALL_PHONE) }, listOf(Manifest.permission.CALL_PHONE)))
    add(PermItem("Arama kaydı", "\"Son aradığım kişi kim\" için.", { it.has(Manifest.permission.READ_CALL_LOG) }, listOf(Manifest.permission.READ_CALL_LOG)))
    add(PermItem("SMS gönderme", "\"Ahmet'e SMS at\" için (her gönderimde onay sorulur).", { it.has(Manifest.permission.SEND_SMS) }, listOf(Manifest.permission.SEND_SMS)))
    add(PermItem("Takvim", "Etkinlik eklemek ve \"bugün neler var\" için.", { it.has(Manifest.permission.WRITE_CALENDAR) && it.has(Manifest.permission.READ_CALENDAR) }, listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)))
    if (Build.VERSION.SDK_INT >= 31) add(PermItem("Yakındaki cihazlar", "Bluetooth durumu ve eşleşmiş cihazlar için.", { it.has(Manifest.permission.BLUETOOTH_CONNECT) }, listOf(Manifest.permission.BLUETOOTH_CONNECT)))
    add(PermItem("Konum (yaklaşık)", "Hava durumunu bulunduğun yere göre vermek için. Verilmezse varsayılan şehir kullanılır.", { it.has(Manifest.permission.ACCESS_COARSE_LOCATION) }, listOf(Manifest.permission.ACCESS_COARSE_LOCATION)))
    add(
        PermItem(
            "Fotoğraf, video ve müzik", "\"Son fotoğrafı bul ve Ayla'ya gönder\", \"telefonumdaki şarkıları listele\" için.",
            { if (Build.VERSION.SDK_INT >= 33) it.has(Manifest.permission.READ_MEDIA_IMAGES) else it.has(Manifest.permission.READ_EXTERNAL_STORAGE) },
            if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        )
    )
    add(PermItem("Bildirim erişimi (WhatsApp)", "WhatsApp mesajlarını okumak ve bildirimden yanıtlamak için. İstediğin zaman kapatabilirsin.", { WhatsAppStore.listenerEnabled(it) }, intent = { Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }))
    add(PermItem("Erişilebilirlik (ROZA WhatsApp okuyucu)", "Mesajlarda gönder tuşuna basmak, istediğin uygulamada film/dizi açmak ve WhatsApp'taki son mesajı okumak için. Yalnızca sen bir şey istediğinde çalışır. Listede ROZA'yı bulamazsan: Uygulama bilgileri > sağ üst ⋮ > 'Kısıtlanmış ayarlara izin ver'.", { com.rasto.assistant.access.RastoAccessibilityService.isEnabled(it) }, intent = { Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) }))
    add(PermItem("Diğer uygulamaların üzerinde göster", "ROZA arka plandayken YouTube, arama ekranı, ayarlar gibi ekranları açabilmesi için. Xiaomi'de ayrıca 'Arka planda açılır pencere' iznini aç.", { Settings.canDrawOverlays(it) }, intent = { Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri(it)) }))
    add(PermItem("Pil optimizasyonundan muaf", "Ekran kapalıyken servisin kapatılmaması için.", { it.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(it.packageName) }, intent = { Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri(it)) }))
    add(PermItem("Sistem ayarlarını değiştirme", "Ekran parlaklığını ayarlamak için.", { Settings.System.canWrite(it) }, intent = { Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri(it)) }))
    if (Build.VERSION.SDK_INT >= 30) add(PermItem("Tüm dosyalara erişim", "PDF ve belgeleri bulmak, kullanıcının onayıyla silmek için. İsteğe bağlı.", { Environment.isExternalStorageManager() }, intent = { Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkgUri(it)) }))
    if (Build.VERSION.SDK_INT >= 31) add(PermItem("Tam zamanlı alarm", "Hatırlatıcıların dakikası dakikasına çalması için.", { it.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() }, intent = { Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri(it)) }))
    add(PermItem("Rahatsız Etmeyin erişimi", "Sessiz moddayken zil sesini değiştirebilmek için.", { it.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted }, intent = { Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS) }))
}

/** Tek tek izin kartları (izin yönetimi ekranında ve ilk açılışta kullanılır). */
@Composable
fun PermissionCards(showAllButton: Boolean = false) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val list = remember(tick) { items() }
    if (showAllButton) {
        val missing = list.filter { p -> p.runtime.isNotEmpty() && !(try { p.granted(ctx) } catch (_: Exception) { false }) }.flatMap { it.runtime }
        if (missing.isNotEmpty()) Button(
            onClick = { launcher.launch(missing.toTypedArray()) },
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = RastoColors.Rose, contentColor = RastoColors.Bg),
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
        ) { Text("Temel izinlerin hepsini ver") }
    }
    list.forEach { p ->
        val ok = try { p.granted(ctx) } catch (_: Exception) { false }
        SectionCard(Modifier.padding(vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(p.title + if (p.required) " *" else "", style = MaterialTheme.typography.titleMedium)
                    Text(p.why, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
                }
                if (ok) Text("Verildi ✓", color = RastoColors.Success)
                else Button(onClick = {
                    if (p.runtime.isNotEmpty()) launcher.launch(p.runtime.toTypedArray())
                    else p.intent?.let { f ->
                        try { ctx.startActivity(f(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {
                            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri(ctx)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                }) { Text("İzin ver") }
            }
        }
    }
}

@Composable
fun PermissionsScreen(vm: MainViewModel, nav: NavController) {
    val ctx = LocalContext.current

    SubPage("İzin yönetimi", nav) {
        Text("Her izin tek bir özellik için kullanılır. Vermediğin izinlerde ROZA o özelliği yapamadığını açıkça söyler.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        SectionTitle("Hızlı ayarlar kutucuğu")
        SectionCard {
            Column {
                Text("Bildirim panelini aşağı kaydır → kalem/düzenle simgesi → ROZA kutucuğunu sürükleyip ekle.", style = MaterialTheme.typography.bodyMedium)
                if (Build.VERSION.SDK_INT >= 33) {
                    Button(onClick = {
                        val sbm = ctx.getSystemService(StatusBarManager::class.java)
                        sbm?.requestAddTileService(
                            ComponentName(ctx, RastoTileService::class.java), "ROZA",
                            Icon.createWithResource(ctx, R.drawable.ic_tile), ctx.mainExecutor
                        ) { }
                    }, modifier = Modifier.padding(top = 8.dp)) { Text("Kutucuğu otomatik ekle") }
                }
            }
        }
        SectionTitle("Varsayılan dijital asistan (isteğe bağlı)")
        SectionCard {
            Column {
                Text("ROZA'yı varsayılan asistan seçersen ana ekran / güç tuşuna uzun basınca doğrudan dinlemeye başlar. Not: Android, sistem düzeyindeki \"Hey Google\" tarzı donanım uyandırmayı yalnızca üretici uygulamalarına açar; ROZA'nın sürekli uyandırması kendi ön plan servisiyle çalışır.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = {
                    val i = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { ctx.startActivity(i) } catch (_: Exception) {
                        try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
                    }
                }, modifier = Modifier.padding(top = 8.dp)) { Text("Asistan ayarını aç") }
            }
        }
        SectionTitle("İzinler")
        PermissionCards()
        OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri(ctx)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }, modifier = Modifier.padding(top = 12.dp)) {
            Text("Uygulama bilgileri (reddedilen izinler için)")
        }
    }
}
