package com.rasto.assistant.ui.screens

import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.rasto.assistant.BuildConfig
import com.rasto.assistant.RastoApp
import com.rasto.assistant.access.RastoAccessibilityService
import com.rasto.assistant.core.ActivityLauncher
import com.rasto.assistant.core.Notifications
import com.rasto.assistant.service.RastoNotificationListener
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.SectionCard
import com.rasto.assistant.ui.components.SectionTitle
import com.rasto.assistant.ui.theme.RastoColors
import com.rasto.assistant.whatsapp.WhatsAppStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

object Diagnostics {
    val backgroundTest = MutableStateFlow("Henüz yapılmadı")

    /** Xiaomi'nin "arka planda açılır pencere" izni (MIUI op 10021). Okunamazsa null. */
    fun xiaomiBackgroundPopup(context: Context): String {
        return try {
            val aom = context.getSystemService(AppOpsManager::class.java)
            val m = AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
            when (m.invoke(aom, 10021, Process.myUid(), context.packageName) as Int) {
                AppOpsManager.MODE_ALLOWED -> "İZİN VERİLDİ ✓"
                AppOpsManager.MODE_IGNORED -> "ENGELLİ ✗ (sorunun sebebi bu)"
                else -> "varsayılan / sor"
            }
        } catch (e: Throwable) { "okunamadı" }
    }

    fun report(context: Context): String = buildString {
        val c = RastoApp.c
        appendLine("ROZA ${BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        appendLine("Servis: ${if (c.controller.serviceRunning.value) "çalışıyor" else "kapalı"} · durum ${c.controller.status.value.state.label}")
        appendLine()
        appendLine("— ARKA PLANDA EKRAN AÇMA —")
        appendLine("Diğer uyg. üzerinde göster: ${if (Settings.canDrawOverlays(context)) "var ✓" else "YOK ✗"}")
        appendLine("Xiaomi arka plan açılır pencere: ${xiaomiBackgroundPopup(context)}")
        appendLine("Pil optimizasyonu muaf: ${if (context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) "evet ✓" else "HAYIR ✗"}")
        appendLine("Son açma sonucu: ${ActivityLauncher.lastOutcome}")
        appendLine("Arka plan testi: ${backgroundTest.value}")
        appendLine()
        appendLine("— ERİŞİLEBİLİRLİK —")
        appendLine("İzin: ${if (RastoAccessibilityService.isEnabled(context)) "açık ✓" else "KAPALI ✗"} · bağlı: ${if (RastoAccessibilityService.instance != null) "evet ✓" else "HAYIR ✗"}")
        appendLine("Son ön plandaki uygulama: ${RastoAccessibilityService.lastForegroundPackage.ifBlank { "-" }}")
        appendLine()
        appendLine("— WHATSAPP BİLDİRİMLERİ —")
        appendLine("Bildirim erişimi izni: ${if (WhatsAppStore.listenerEnabled(context)) "var ✓" else "YOK ✗"}")
        val inst = RastoNotificationListener.instance
        appendLine("Dinleyici bağlantısı: ${if (inst != null) "bağlı ✓" else "KOPUK ✗"}")
        if (inst != null) {
            val all = try { inst.activeNotifications?.toList() ?: emptyList() } catch (e: Exception) { emptyList() }
            appendLine("Paneldeki toplam bildirim: ${all.size}")
            val wa = all.filter { it.packageName in WhatsAppStore.PACKAGES }
            appendLine("Paneldeki WhatsApp bildirimi: ${wa.size}")
            wa.take(8).forEach { sbn ->
                val n = sbn.notification
                val title = n.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()?.take(20) ?: "-"
                val summary = n.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0
                val reason = try { WhatsAppStore.handle(sbn) } catch (e: Exception) { "hata: ${e.message}" }
                appendLine(" • \"$title\" kat=${n.category ?: "-"} özet=${if (summary) "e" else "h"} → $reason")
            }
        }
        appendLine("Kayıtlı WhatsApp mesajı: ${WhatsAppStore.count()}")
        appendLine()
        appendLine("— SON UYGULAMA GÖREVİ —")
        append(context.getSharedPreferences("rasto_app_control_debug", Context.MODE_PRIVATE).getString("last", null) ?: "henüz yok\n")
    }
}

@Composable
fun DiagnosticsScreen(vm: MainViewModel, nav: NavController) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("") }
    val bg by Diagnostics.backgroundTest.collectAsState()
    LaunchedEffect(tick, bg) { text = Diagnostics.report(ctx) }
    SubPage("Tanılama", nav) {
        Text("Bir özellik çalışmıyorsa bu ekranın görüntüsünü gönder; sorunun sebebi burada görünür.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Button(onClick = { RastoNotificationListener.rebind(ctx); tick++ }) { Text("Yenile") }
            OutlinedButton(onClick = {
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ROZA tanılama", text))
            }) { Text("Kopyala") }
        }
        SectionCard { Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp) }

        SectionTitle("Arka planda açma testi")
        SectionCard {
            Column {
                Text("Butona bas, 6 saniye içinde ana ekrana dön. ROZA arka plandayken YouTube'u açmayı deneyecek ve sonucu bildirimle söyleyecek.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = {
                    Diagnostics.backgroundTest.value = "bekleniyor…"
                    val app = ctx.applicationContext
                    RastoApp.c.scope.launch {
                        delay(6000)
                        val intent = app.packageManager.getLaunchIntentForPackage("com.google.android.youtube")
                            ?: Intent(Settings.ACTION_SETTINGS)
                        val o = ActivityLauncher.launch(app, intent, "ROZA testi")
                        val msg = when (o) {
                            ActivityLauncher.Outcome.OPENED -> "BAŞARILI ✓ arka planda açabildi"
                            ActivityLauncher.Outcome.BLOCKED -> "ENGELLENDİ ✗ telefon izin vermedi"
                            ActivityLauncher.Outcome.UNVERIFIED -> "doğrulanamadı (erişilebilirlik kapalı) – YouTube açıldı mı?"
                            ActivityLauncher.Outcome.NOTIFIED -> "izin yok, bildirim gönderildi"
                            else -> o.name
                        }
                        Diagnostics.backgroundTest.value = msg
                        Notifications.alert(app, "ROZA arka plan testi", msg)
                    }
                }, modifier = Modifier.padding(top = 8.dp)) { Text("Testi başlat") }
            }
        }

        SectionTitle("WhatsApp/Telegram'da benim göndermem için")
        SectionCard {
            Column {
                val a11y = com.rasto.assistant.access.RastoAccessibilityService.isEnabled(ctx)
                Text(if (a11y) "Erişilebilirlik izni AÇIK ✓ — mesajları ben gönderebilirim." else "Erişilebilirlik izni KAPALI — mesajı hazırlarım ama gönder tuşuna senin basman gerekir.",
                    style = MaterialTheme.typography.bodyMedium, color = if (a11y) RastoColors.Success else RastoColors.Warning)
                if (!a11y) {
                    val canSelf = com.rasto.assistant.access.RastoAccessibilityService.canSelfEnable(ctx)
                    if (canSelf) {
                        Button(onClick = { com.rasto.assistant.access.RastoAccessibilityService.tryEnable(ctx) }, modifier = Modifier.padding(top = 6.dp)) { Text("İzni şimdi aç") }
                    } else {
                        Text("aShell ile (Ayarlar elle açılamıyorsa):\n1) Geliştirici seçenekleri → \"USB hata ayıklama (Güvenlik ayarları)\" → Aç\n2) aShell'de şunu çalıştır (Xiaomi kapatırsa yeniden çalıştır):",
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                        Text(A11Y_CMD, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                        OutlinedButton(onClick = {
                            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ROZA erişilebilirlik", A11Y_CMD))
                        }) { Text("Komutu kopyala") }
                        Text("Ya da elle: Ayarlar → Ek ayarlar → Erişilebilirlik → Yüklü uygulamalar → \"ROZA WhatsApp okuyucu\" → Aç.",
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                        OutlinedButton(onClick = {
                            try { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
                        }, modifier = Modifier.padding(top = 4.dp)) { Text("Erişilebilirlik ayarlarını aç") }
                    }
                }
            }
        }

        SectionTitle("Engelleniyorsa çözüm (Xiaomi / HyperOS)")
        SectionCard {
            Column {
                Text("aShell'de (Shizuku bağlıyken) şunu çalıştır:", style = MaterialTheme.typography.bodyMedium)
                Text("appops set com.rasto.assistant 10021 allow; appops set com.rasto.assistant 10020 allow; echo BITTI", fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                Text("Ya da elle: Ayarlar → Uygulamalar → ROZA → Diğer izinler → \"Arka planda çalışırken açılır pencereleri göster\" ve \"Kilit ekranında göster\" → İzin ver.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = {
                    val intents = listOf(
                        Intent("miui.intent.action.APP_PERM_EDITOR").setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity").putExtra("extra_pkgname", ctx.packageName),
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${ctx.packageName}")),
                    )
                    for (i in intents) { try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); break } catch (_: Exception) { } }
                }, modifier = Modifier.padding(top = 8.dp)) { Text("Diğer izinler ekranını aç") }
            }
        }
    }
}

/**
 * aShell (Shizuku) komutu: ROZA'ya WRITE_SECURE_SETTINGS verir ve erişilebilirlik servisini açar.
 * Xiaomi'de kabuğun bu yetkisi yalnızca "USB hata ayıklama (Güvenlik ayarları)" açıkken vardır.
 * Bundan sonra Xiaomi servisi kapatırsa ROZA açılışta kendini yeniden açar.
 */
const val A11Y_CMD = "settings put secure enabled_accessibility_services com.rasto.assistant/com.rasto.assistant.access.RastoAccessibilityService; settings put secure accessibility_enabled 1; echo BITTI"
