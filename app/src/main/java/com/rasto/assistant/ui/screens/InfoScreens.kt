package com.rasto.assistant.ui.screens

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.rasto.assistant.BuildConfig
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.SectionCard
import com.rasto.assistant.ui.components.SectionTitle
import com.rasto.assistant.ui.components.SwitchRow
import com.rasto.assistant.ui.theme.RastoColors

private fun tryStart(ctx: Context, vararg intents: Intent): Boolean {
    for (i in intents) {
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: Exception) { }
    }
    return false
}

private fun appDetails(ctx: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

@Composable
private fun GuideStep(n: Int, title: String, body: String, button: String? = null, onClick: (() -> Unit)? = null) {
    SectionCard(Modifier.padding(vertical = 4.dp)) {
        Column {
            Text("$n. $title", style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
            if (button != null && onClick != null) OutlinedButton(onClick = onClick, modifier = Modifier.padding(top = 8.dp)) { Text(button) }
        }
    }
}

@Composable
fun XiaomiGuideScreen(nav: NavController) {
    val ctx = LocalContext.current
    SubPage("Xiaomi / HyperOS rehberi", nav) {
        SectionCard {
            Text(
                "Xiaomi, POCO ve Redmi telefonlar arka plandaki uygulamaları agresif biçimde kapatır. Aşağıdaki ayarlar RASTO'nun ekran kapalıyken dinlemeye devam etme şansını belirgin şekilde artırır. Ancak hiçbir ayar her cihazda kesintisiz çalışmayı garanti etmez; sistem güncellemeleri bu davranışı değiştirebilir.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        SectionTitle("Adımlar")
        GuideStep(1, "Otomatik başlatma", "Güvenlik > Uygulamalar > İzinler > Otomatik başlatma > RASTO'yu aç.", "Otomatik başlatmayı aç") {
            tryStart(
                ctx,
                Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                appDetails(ctx)
            )
        }
        GuideStep(2, "Pil tasarrufu: Kısıtlama yok", "Uygulama bilgileri > Pil tasarrufu > \"Kısıtlama yok\" seç.", "Pil ayarını aç") {
            tryStart(
                ctx,
                Intent("miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY").putExtra("package_name", ctx.packageName).putExtra("package_label", "RASTO"),
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")),
                appDetails(ctx)
            )
        }
        GuideStep(3, "Diğer izinler", "Uygulama bilgileri > Diğer izinler: \"Arka planda çalışırken açılır pencere göster\", \"Kilit ekranında göster\" ve \"Kısayol oluştur\" izinlerini aç. Bu, RASTO'nun ekran kilitliyken arama/YouTube gibi ekranları açabilmesi için gerekir.", "Diğer izinleri aç") {
            tryStart(
                ctx,
                Intent("miui.intent.action.APP_PERM_EDITOR").setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity").putExtra("extra_pkgname", ctx.packageName),
                Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", ctx.packageName),
                appDetails(ctx)
            )
        }
        GuideStep(4, "Son uygulamalarda kilitle", "Son uygulamalar ekranını aç, RASTO kartına uzun bas (veya aşağı çek) ve kilit simgesine dokun. Böylece \"Tümünü temizle\" RASTO'yu kapatmaz.")
        GuideStep(5, "Bildirimler", "RASTO'nun bildirimlerine izin ver. Kalıcı \"RASTO aktif\" bildirimi Android'in mikrofonun kullanıldığını göstermesi için zorunludur; kapatılırsa servis çalışamaz.", "Bildirim ayarlarını aç") {
            tryStart(ctx, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName), appDetails(ctx))
        }
        GuideStep(6, "Diğer uygulamaların üzerinde göster", "RASTO'nun arka plandan ekran açabilmesi için gerekli.", "İzni aç") {
            tryStart(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")), appDetails(ctx))
        }
        SectionTitle("Bilinen sınırlar")
        SectionCard {
            Text(
                "• Android 14+ kuralı gereği mikrofon servisi yalnızca sen RASTO'yu açtığında (kutucuk, uygulama veya bildirim) başlayabilir. Sistem RASTO'yu tamamen kapatırsa kendiliğinden yeniden mikrofonu açamaz; bunun yerine \"RASTO durdu\" bildirimi gösterir, dokunman yeterli.\n" +
                    "• Telefon görüşmesi sırasında RASTO mikrofonu bırakır, görüşme bitince otomatik devam eder.\n" +
                    "• Ultra pil tasarrufu modu açıkken arka plan servisleri durdurulur.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
fun PrivacyScreen(vm: MainViewModel, nav: NavController) {
    val ctx = LocalContext.current
    val s by vm.settings.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    SubPage("Gizlilik", nav) {
        SectionCard {
            Text(
                "• Sürekli dinleme yalnızca sen açtığında çalışır ve Android'in mikrofon göstergesiyle görünür.\n" +
                    "• Uyandırma kelimesi tamamen telefonda algılanır. \"Rasto\" demeden önceki sesler kaydedilmez, hiçbir sunucuya gönderilmez.\n" +
                    "• Komutun metne çevrilmesi: Android ses tanıma seçiliyse komut sesin cihazdaki ses tanıma servisine (genellikle Google) gider; \"Yalnızca çevrimdışı\" seçersen hiçbir ses telefondan çıkmaz.\n" +
                    "• Yapay zekâ sağlayıcı eklediysen yalnızca komut METNİ ve kısa bağlam o sağlayıcıya gönderilir.\n" +
                    "• WhatsApp mesajları bildirimlerden okunur; istersen son 100 mesaj (en fazla 7 gün) yalnızca bu telefonda saklanır, hiçbir yere gönderilmez. Erişilebilirlik izni verirsen RASTO yalnızca WhatsApp sohbet listesini okur, sohbetlere girmez.\n" +
                    "• Mesaj göndermek, dosya silmek, hafızayı silmek gibi işlemler her zaman onayını ister.\n" +
                    "• API anahtarları Android Keystore ile şifreli saklanır.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        SectionTitle("Ayarlar")
        SectionCard {
            Column {
                SwitchRow("Konuşma geçmişini kaydet", "Kapalıyken sohbetler cihazda saklanmaz", s.saveConversations) { v -> vm.update { it.copy(saveConversations = v) } }
                SwitchRow("WhatsApp mesaj geçmişini sakla", "Bildirimlerden gelen son 100 mesaj (7 gün) yalnızca bu telefonda saklanır; bildirimi silsen de okuyabilirim", s.keepWhatsAppHistory) { v ->
                    vm.update { it.copy(keepWhatsAppHistory = v) }
                    com.rasto.assistant.whatsapp.WhatsAppStore.keepHistory = v
                    if (!v) com.rasto.assistant.whatsapp.WhatsAppStore.clear()
                }
                SwitchRow("Kişisel hafıza", "Kapalıyken \"bunu hatırla\" kaydetmez ve yapay zekâya gönderilmez", s.memoryEnabled) { v -> vm.update { it.copy(memoryEnabled = v) } }
            }
        }
        SectionTitle("Veri silme")
        SectionCard {
            Column {
                OutlinedButton(onClick = { vm.clearConversation() }) { Text("Konuşma geçmişini sil") }
                OutlinedButton(onClick = { vm.clearHistory() }) { Text("Komut geçmişini sil") }
                OutlinedButton(onClick = { vm.wipeKeys() }) { Text("Bütün API anahtarlarını sil") }
                Button(onClick = { confirm = true }) { Text("Bütün hafızayı sil") }
                OutlinedButton(onClick = { tryStart(ctx, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) { Text("Bildirim erişimini kapat") }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Bütün hafıza silinsin mi?") },
            text = { Text("Bilgiler, notlar ve hatırlatıcılar kalıcı olarak silinir.") },
            confirmButton = { TextButton(onClick = { vm.clearMemory(); confirm = false }) { Text("Sil", color = RastoColors.Error) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Vazgeç") } }
        )
    }
}

@Composable
fun AboutScreen(nav: NavController) {
    SubPage("Hakkında", nav) {
        SectionCard {
            Column {
                Text("RASTO", style = MaterialTheme.typography.displaySmall)
                Text("Sürüm ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = RastoColors.TextDim)
                Text("Telefonunu yönet. Bilgiye ulaş. Sadece RASTO'ya seslen.", modifier = Modifier.padding(top = 8.dp))
            }
        }
        SectionTitle("Açık kaynak ve servisler")
        SectionCard {
            Text(
                "• Vosk / vosk-model-small-tr-0.3 — Apache 2.0 (cihaz üzerinde konuşma tanıma)\n" +
                    "• JNA — Apache 2.0 / LGPL\n" +
                    "• AndroidX, Jetpack Compose, Room — Apache 2.0\n" +
                    "• Open-Meteo — CC BY 4.0 (hava durumu)\n" +
                    "• Frankfurter / Avrupa Merkez Bankası, open.er-api.com — döviz\n" +
                    "• Google Haberler RSS, Vikipedi, DuckDuckGo — arama\n" +
                    "• MyMemory — ücretsiz çeviri",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        SectionTitle("Bilinen sınırlar (dürüst liste)")
        SectionCard {
            Text(
                "• Android, üçüncü taraf uygulamaların Wi-Fi, Bluetooth (Android 13+), mobil veri ve uçak modunu doğrudan açıp kapatmasına izin vermez; RASTO ilgili paneli açar.\n" +
                    "• WhatsApp'ta, bildirimden yanıtlanabilen sohbetlere mesaj doğrudan gönderilir. Diğerlerinde sohbet mesaj yazılmış olarak açılır, gönder tuşuna senin basman gerekir.\n" +
                    "• YouTube'da istenen şarkının ilk videosu doğrudan açılır. YouTube sayfa yapısını değiştirirse geçici olarak arama sonuçları açılabilir.\n" +
                    "• Arka plandan ekran açmak için 'Diğer uygulamaların üzerinde göster' izni gerekir; yoksa RASTO dokunarak açma bildirimi gönderir.\n" +
                    "• Türkçe küçük çevrimdışı modelin doğruluğu Google ses tanımadan düşüktür; internet varken komutlar Android tanıyıcıyla çözülür.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
