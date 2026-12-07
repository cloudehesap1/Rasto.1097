package com.rasto.assistant.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.rasto.assistant.access.RastoAccessibilityService
import com.rasto.assistant.ai.ondevice.OnDeviceAi
import com.rasto.assistant.audio.VoskModelManager
import com.rasto.assistant.data.AiProviderType
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.SectionTitle
import com.rasto.assistant.ui.theme.RastoColors
import com.rasto.assistant.whatsapp.WhatsAppStore

/** Yetenek / kurulum ekranlarında kullanılan gerçek izin kontrolleri. */
object Caps {
    fun has(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
    fun mic(c: Context) = has(c, Manifest.permission.RECORD_AUDIO)
    fun notif(c: Context) = Build.VERSION.SDK_INT < 33 || has(c, Manifest.permission.POST_NOTIFICATIONS)
    fun listener(c: Context) = try { WhatsAppStore.listenerEnabled(c) } catch (_: Exception) { false }
    fun access(c: Context) = try { RastoAccessibilityService.isEnabled(c) } catch (_: Exception) { false }
    fun battery(c: Context) = try { c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName) } catch (_: Exception) { false }
    fun overlay(c: Context) = Settings.canDrawOverlays(c)
    fun writeSettings(c: Context) = Settings.System.canWrite(c)
    fun pkg(c: Context): Uri = Uri.parse("package:${c.packageName}")

    /** Kurulum sihirbazının gösterilmesi gerekiyor mu (ilk açılış ve temel izin eksik). */
    fun needsSetup(c: Context): Boolean {
        val done = c.getSharedPreferences("rasto_setup", Context.MODE_PRIVATE).getBoolean("done", false)
        return !done && !(mic(c) && notif(c) && listener(c))
    }
    fun markSetupDone(c: Context) = c.getSharedPreferences("rasto_setup", Context.MODE_PRIVATE).edit().putBoolean("done", true).apply()

    fun open(c: Context, i: Intent) {
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {
            try { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(c)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
        }
    }
}

private enum class Need { NONE, INTERNET, OPTIONAL }

private data class Skill(
    val title: String,
    val desc: String,
    val examples: List<String>,
    val need: Need,
    /** null = hazır; dolu = eksik olanın kısa açıklaması */
    val missing: (Context) -> String?,
)

private fun skills(vm: MainViewModel): List<Skill> {
    val c = vm.c
    return listOf(
        Skill("Uyandırma kelimesi", "Ekran kapalıyken bile \"Rasto\" dediğinde dinlemeye başlar.", listOf("Rasto"), Need.NONE) { ctx ->
            when {
                !Caps.mic(ctx) -> "Mikrofon izni"
                c.models.status.value !is VoskModelManager.Status.Ready -> "Ses modeli hazırlanıyor"
                else -> null
            }
        },
        Skill("Telefon kontrolü", "Fener, ses, parlaklık, Wi-Fi/Bluetooth panelleri, rahatsız etme, pil ve depolama.", listOf("feneri aç", "sesi yüzde 30 yap", "parlaklığı artır", "pil durumu"), Need.NONE) { ctx ->
            if (!Caps.writeSettings(ctx)) "Parlaklık için 'Sistem ayarlarını değiştirme'" else null
        },
        Skill("Uygulama ve ekran gezinme", "Uygulama açma, geri, ana ekran, son uygulamaya dönme, bildirim paneli, ekran görüntüsü.", listOf("YouTube'u aç", "önceki uygulamaya dön", "ekran görüntüsü al"), Need.NONE) { ctx ->
            if (!Caps.access(ctx)) "Erişilebilirlik servisi" else null
        },
        Skill("Arama ve rehber", "Kişiyi arama, numarasını söyleme, son aramalar.", listOf("annemi ara", "Ahmet'in numarası ne", "son aradığım kim"), Need.NONE) { ctx ->
            val miss = listOfNotNull(
                "Kişiler".takeIf { !Caps.has(ctx, Manifest.permission.READ_CONTACTS) },
                "Telefon".takeIf { !Caps.has(ctx, Manifest.permission.CALL_PHONE) },
            )
            if (miss.isEmpty()) null else miss.joinToString(", ")
        },
        Skill("SMS", "Mesajı yazar, göndermeden önce mutlaka onay ister.", listOf("Ahmet'e SMS at geliyorum"), Need.NONE) { ctx ->
            if (!Caps.has(ctx, Manifest.permission.SEND_SMS)) "SMS izni (yoksa mesaj uygulaması açılır)" else null
        },
        Skill("WhatsApp", "Son mesajı okur (okunmuş olsa bile), yanıt taslağı hazırlar, onayınla gönderir.", listOf("son WhatsApp mesajımı oku", "Ayşe'ye cevap yaz", "Ahmet'e WhatsApp'tan yazdım de"), Need.NONE) { ctx ->
            when {
                !Caps.listener(ctx) -> "Bildirim erişimi"
                !Caps.access(ctx) -> "Okunmuş mesajlar için erişilebilirlik"
                else -> null
            }
        },
        Skill("Galeri, müzik ve dosyalar", "Son fotoğrafı/videoyu, telefondaki şarkıları, ses kayıtlarını, PDF'leri bulur; tarihe, isme, WhatsApp/Telegram klasörüne göre arar.", listOf("galerideki son fotoğrafı göster", "telefonumdaki şarkıları listele", "dün çektiğim fotoğraflar"), Need.NONE) { ctx ->
            if (Build.VERSION.SDK_INT >= 33 && !Caps.has(ctx, Manifest.permission.READ_MEDIA_IMAGES)) "Fotoğraf, video ve müzik izni" else null
        },
        Skill("Dosya gönderme", "Bulduğu ya da çektiği dosyayı WhatsApp/Telegram'dan kişiye gönderir; onay ister, gönderimi doğrulamaya çalışır.", listOf("son fotoğrafı WhatsApp'tan Angelica'ya gönder", "son çektiğim fotoğrafı Telegram'dan gönder"), Need.NONE) { ctx ->
            if (!Caps.access(ctx)) "Erişilebilirlik (gönder tuşu için)" else null
        },
        Skill("Kamera", "Ön/arka kamera, geri sayımlı selfie, fotoğraf ve video; galeriye kaydeder.", listOf("10 saniye sonra selfie çek", "fotoğraf çek", "5 saniye sonra video kaydına başla"), Need.NONE) { ctx ->
            if (!Caps.has(ctx, Manifest.permission.CAMERA)) "Kamera izni" else null
        },
        Skill("Bildirimler", "Gelen bildirimleri okur, uygulamaya göre özetler, onayla temizler.", listOf("bildirimlerimi oku", "bildirimleri özetle", "bildirimleri temizle"), Need.NONE) { ctx ->
            if (!Caps.listener(ctx)) "Bildirim erişimi" else null
        },
        Skill("Alarm, zamanlayıcı, hatırlatıcı", "Saat sorarak alarm kurar, hatırlatır, sıradaki alarmı söyler.", listOf("yarın için alarm kur", "10 dakika sonra ocağı hatırlat", "sıradaki alarm ne zaman"), Need.NONE) { ctx ->
            if (!Caps.notif(ctx)) "Bildirim izni" else null
        },
        Skill("Takvim ve gündem", "Etkinlik ekler; bugün/yarın planını alarm, hatırlatıcı ve görevlerle birlikte söyler.", listOf("yarın saat 3'te toplantı ekle", "bugün neler var"), Need.NONE) { ctx ->
            if (!Caps.has(ctx, Manifest.permission.READ_CALENDAR) || !Caps.has(ctx, Manifest.permission.WRITE_CALENDAR)) "Takvim izni (yoksa takvim uygulaması açılır)" else null
        },
        Skill("Hafıza ve görevler", "Söylediklerini hatırlar, yapılacaklar listesini tutar. Tamamen telefonda.", listOf("en sevdiğim renk mavi, bunu hatırla", "süt almayı yapılacaklara ekle", "neyi hatırlıyorsun"), Need.NONE) { null },
        Skill("Rutinler", "Tek cümleyle birden çok işi sırayla yapar. Rutinler sekmesinden düzenlenir.", listOf("işe gidiyorum", "iyi geceler"), Need.NONE) { null },
        Skill("Müzik ve YouTube", "Şarkıyı arar ve seçtiğin YouTube uygulamasında doğrudan açar. Anahtar gerekmez.", listOf("Tarkan Kuzu Kuzu aç", "son şarkıyı tekrar aç"), Need.INTERNET) { null },
        Skill("Araştırma", "Web'de arar, kaynaklı kısa cevap verir; haber, hava, döviz, sayfa özeti.", listOf("dünyanın en büyük hayvanı ne", "bugün hava nasıl", "dolar kaç TL", "bu sayfayı özetle"), Need.INTERNET) { null },
        Skill("Çeviri", "Metni veya son okunan mesajı istediğin dile çevirir.", listOf("bunu İngilizceye çevir", "son mesajı Türkçeye çevir"), Need.INTERNET) { null },
        Skill("Telefondaki yapay zekâ", "Açık kaynak Qwen modeli: internetsiz özet ve sohbet. Ayarlar'dan indirilir.", listOf("bana kısa bir fıkra anlat"), Need.OPTIONAL) { _ ->
            if (c.onDevice.states.value.values.none { it is OnDeviceAi.State.Ready }) "Model indirilmedi"
            else if (!c.settings.state.value.useOnDeviceAi) "Ayarlarda kapalı" else null
        },
        Skill("Bulut yapay zekâ", "Kendi anahtarınla Gemini, Groq vb. Serbest sohbet ve karmaşık istekler.", listOf("bana haftalık bir spor planı yap"), Need.OPTIONAL) { _ ->
            if (c.settings.state.value.aiProvider == AiProviderType.NONE) "Ayarlanmadı (isteğe bağlı)" else null
        },
    )
}

@Composable
private fun rememberResumeTick(): Int {
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return tick
}

@Composable
fun SkillsScreen(vm: MainViewModel, nav: NavController) {
    val ctx = LocalContext.current
    val tick = rememberResumeTick()
    val model by vm.modelStatus.collectAsState()
    val settings by vm.settings.collectAsState()
    val od by vm.c.onDevice.states.collectAsState()
    val online = remember(tick) { vm.online() }
    val list = remember(tick, model, settings, od) { skills(vm).map { it to it.missing(ctx) } }
    val ready = list.count { it.second == null }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Yetenekler", style = MaterialTheme.typography.headlineSmall)
        Text(
            "$ready / ${list.size} yetenek hazır · ${if (online) "çevrimiçi" else "çevrimdışı"}. Bir örneğe dokunursan RASTO onu hemen dener.",
            style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim
        )
        list.forEach { (s, miss) ->
            val netBlocked = s.need == Need.INTERNET && !online
            val ok = miss == null && !netBlocked
            Column(
                Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(16.dp))
                    .background(RastoColors.Surface)
                    .border(1.dp, if (ok) RastoColors.Cyan.copy(alpha = 0.25f) else RastoColors.Outline, RoundedCornerShape(16.dp))
                    .padding(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) RastoColors.Cyan else if (s.need == Need.OPTIONAL) RastoColors.TextDim else RastoColors.Warning))
                    Spacer(Modifier.width(8.dp))
                    Text(s.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Tag(when (s.need) { Need.NONE -> "ÇEVRİMDIŞI"; Need.INTERNET -> "İNTERNET"; Need.OPTIONAL -> "İSTEĞE BAĞLI" })
                }
                Text(s.desc, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, modifier = Modifier.padding(top = 4.dp))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    s.examples.take(2).forEach { ex ->
                        Text(
                            "“$ex”", style = MaterialTheme.typography.labelLarge, color = RastoColors.Cyan,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { vm.send(ex); nav.navigate("home") }.padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }
                when {
                    miss != null -> TextButton(onClick = {
                        when (s.title) {
                            "Telefondaki yapay zekâ" -> nav.navigate("settings/ondevice")
                            "Bulut yapay zekâ" -> nav.navigate("settings/ai")
                            "Uyandırma kelimesi" -> nav.navigate("settings/wake")
                            else -> nav.navigate("settings/permissions")
                        }
                    }) { Text("Eksik: $miss → düzelt", color = RastoColors.Warning) }
                    netBlocked -> Text("İnternet bağlantısı yok", color = RastoColors.Warning, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Tag(text: String) {
    Text(
        text, fontSize = 9.sp, letterSpacing = 1.sp, fontFamily = FontFamily.Monospace, color = RastoColors.TextDim,
        modifier = Modifier.border(1.dp, RastoColors.Outline, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** İlk açılış kurulum sihirbazı: temel izinler + Xiaomi ayarları + isteğe bağlı model. */
@Composable
fun SetupScreen(vm: MainViewModel, nav: NavController) {
    val ctx = LocalContext.current
    val tick = rememberResumeTick()
    var t2 by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { t2++ }
    val running by vm.serviceRunning.collectAsState()
    val isXiaomi = remember { Build.MANUFACTURER.lowercase().let { it.contains("xiaomi") || it.contains("redmi") || it.contains("poco") } }

    data class Step(val title: String, val body: String, val done: Boolean, val button: String, val action: () -> Unit)
    val steps = remember(tick, t2, running) {
        buildList {
            val basics = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.READ_CONTACTS); add(Manifest.permission.CALL_PHONE)
            }
            add(Step("Mikrofon, bildirim, kişiler", "Sesli komut, hatırlatıcılar ve \"annemi ara\" için.", basics.all { Caps.has(ctx, it) }, "İzin ver") { launcher.launch(basics.toTypedArray()) })
            add(Step("Bildirim erişimi", "WhatsApp mesajlarını ve bildirimleri okuyabilmek için. Listeden RASTO'yu aç.", Caps.listener(ctx), "Ayarı aç") { Caps.open(ctx, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
            add(Step("Erişilebilirlik", "Uygulamaları arka planda açmak, geri/ana ekran ve okunmuş WhatsApp mesajları için. Yüklü uygulamalar > RASTO > aç. Görünmezse: Uygulama bilgileri > ⋮ > Kısıtlanmış ayarlara izin ver.", Caps.access(ctx), "Ayarı aç") { Caps.open(ctx, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
            add(Step("Pil kısıtlaması yok", "Ekran kapalıyken dinlemenin kesilmemesi için.", Caps.battery(ctx), "Ayarı aç") { Caps.open(ctx, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Caps.pkg(ctx))) })
            add(Step("Diğer uygulamaların üzerinde göster", "Arka plandayken YouTube, arama ekranı gibi pencereleri açabilmek için.", Caps.overlay(ctx), "Ayarı aç") { Caps.open(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Caps.pkg(ctx))) })
            if (isXiaomi) add(Step("Xiaomi ayarları", "Otomatik başlatma ve 'arka planda açılır pencere' izinleri. RASTO bunları kontrol edemez; rehberden tek tek aç.", false, "Rehberi aç") { nav.navigate("settings/xiaomi") })
            add(Step("Sürekli dinlemeyi başlat", "Sonra \"Rasto\" demen yeterli.", running, "Başlat") { if (Caps.mic(ctx)) vm.startService() else launcher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) })
        }
    }
    val doneCount = steps.count { it.done }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("RASTO KURULUM", style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 3.sp, fontFamily = FontFamily.Monospace), color = RastoColors.Cyan)
        Text("Birkaç adımda hazır", style = MaterialTheme.typography.headlineSmall)
        Text("$doneCount / ${steps.size} adım tamam. Her izin tek bir özellik için kullanılır; vermediklerini RASTO yapamadığını açıkça söyler.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        SectionTitle("Adımlar")
        steps.forEachIndexed { i, s ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(RastoColors.Surface)
                    .border(1.dp, if (s.done) RastoColors.Cyan.copy(alpha = 0.3f) else RastoColors.Outline, RoundedCornerShape(16.dp)).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape).background(if (s.done) RastoColors.Cyan else Color.Transparent).border(1.dp, RastoColors.Cyan, CircleShape),
                    contentAlignment = Alignment.Center
                ) { Text(if (s.done) "✓" else "${i + 1}", color = if (s.done) RastoColors.Bg else RastoColors.Cyan) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.title, style = MaterialTheme.typography.titleMedium)
                    Text(s.body, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
                    if (!s.done) OutlinedButton(onClick = s.action, modifier = Modifier.padding(top = 6.dp)) { Text(s.button) }
                }
            }
        }
        SectionTitle("İsteğe bağlı")
        OutlinedButton(onClick = { nav.navigate("settings/ondevice") }, modifier = Modifier.fillMaxWidth()) { Text("Telefondaki ücretsiz yapay zekâyı indir") }
        OutlinedButton(onClick = { nav.navigate("settings/permissions") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("Tüm izinler (SMS, takvim, parlaklık…)") }
        Button(
            onClick = { Caps.markSetupDone(ctx); nav.navigate("home") { popUpTo("home") { inclusive = true } } },
            colors = ButtonDefaults.buttonColors(containerColor = RastoColors.Cyan, contentColor = RastoColors.Bg),
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).height(52.dp), shape = RoundedCornerShape(16.dp)
        ) { Text(if (doneCount == steps.size) "Bitti" else "Şimdilik bu kadar") }
        Spacer(Modifier.height(24.dp))
    }
}
