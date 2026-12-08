package com.rasto.assistant.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.rasto.assistant.audio.VoskModelManager
import com.rasto.assistant.data.AiProviderType
import com.rasto.assistant.data.RoutineEntity
import com.rasto.assistant.data.SecureStore
import com.rasto.assistant.data.SttMode
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.NavRow
import com.rasto.assistant.ui.components.SectionCard
import com.rasto.assistant.ui.components.SectionTitle
import com.rasto.assistant.ui.components.SwitchRow
import com.rasto.assistant.ui.theme.RastoColors
import kotlin.math.roundToInt

@Composable
fun SubPage(title: String, nav: NavController, content: @Composable () -> Unit) {
    // Alt menü sekmesi olarak açıldıysa geri tuşu gösterme
    val isTab = nav.currentBackStackEntry?.destination?.route in setOf("routines", "skills", "memory")
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!isTab) IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.Filled.ArrowBack, "Geri") }
            else Spacer(Modifier.padding(start = 8.dp))
            Text(title, style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            content()
            Spacer(Modifier.height(32.dp))
        }
    }
}

private val sensLabels = listOf("Sıkı (az yanlış uyanma)", "Normal", "Hassas (uzaktan / kısık ses)", "Çok hassas (alçak ses / fısıltıya yakın)")

@Composable
fun SettingsScreen(vm: MainViewModel, nav: NavController) {
    val s by vm.settings.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Ayarlar", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        SectionCard {
            Column {
                NavRow(Icons.Filled.Chat, "Sohbet", "Yazışma geçmişi ve yazarak konuşma") { nav.navigate("chat") }
                NavRow(Icons.Filled.History, "Komut geçmişi", "Ne dedin, ROZA ne yaptı") { nav.navigate("history") }
                NavRow(Icons.Filled.AutoAwesome, "Kurulum sihirbazı", "Temel izinleri adım adım ver") { nav.navigate("setup") }
                NavRow(Icons.Filled.PhoneAndroid, "Telefondaki yapay zekâ (ücretsiz)", "Açık kaynak Qwen 2.5 · internetsiz çalışır") { nav.navigate("settings/ondevice") }
                NavRow(Icons.Filled.SmartToy, "Bulut yapay zekâ (isteğe bağlı)", s.aiProvider.label) { nav.navigate("settings/ai") }
                NavRow(Icons.Filled.Lock, "İzin yönetimi", "Mikrofon, rehber, bildirim erişimi…") { nav.navigate("settings/permissions") }
                NavRow(Icons.Filled.GraphicEq, "Wake word", "Hassasiyet, model, canlı test") { nav.navigate("settings/wake") }
                NavRow(Icons.Filled.RecordVoiceOver, "Ses ve konuşma", "Konuşma hızı, ses seçimi, tanıma") { nav.navigate("settings/voice") }
                NavRow(Icons.Filled.Apps, "Uygulamalarım", "Film, müzik, mesaj, tarayıcı, harita için hangi uygulama") { nav.navigate("settings/apps") }
                NavRow(Icons.Filled.MusicNote, "Müzik / YouTube uygulaması", if (s.youtubePackage.isBlank()) "Otomatik" else s.youtubePackage) { nav.navigate("settings/music") }
                NavRow(Icons.Filled.AutoAwesome, "Hızlı işlemler ve rutinler", "Tek cümleyle çok adımlı görevler") { nav.navigate("settings/routines") }
                NavRow(Icons.Filled.PhoneAndroid, "Xiaomi / HyperOS rehberi", "Arka planda kesintisiz çalışma") { nav.navigate("settings/xiaomi") }
                NavRow(Icons.Filled.Info, "Tanılama", "Çalışmayan bir şey varsa buraya bak") { nav.navigate("settings/diag") }
                NavRow(Icons.Filled.Shield, "Gizlilik", "Ne saklanır, ne gönderilir") { nav.navigate("settings/privacy") }
                NavRow(Icons.Filled.Info, "Hakkında", "Sürüm, lisanslar, bilinen sınırlar") { nav.navigate("settings/about") }
            }
        }
    }
}

@Composable
fun <T> Picker(label: String, current: String, options: List<T>, text: (T) -> String, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = RastoColors.TextDim)
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Text(current, modifier = Modifier.weight(1f))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(text(o)) }, onClick = { onPick(o); open = false }) }
        }
    }
}

@Composable
private fun KeyField(vm: MainViewModel, name: String, label: String, help: String) {
    var value by remember { mutableStateOf("") }
    var has by remember { mutableStateOf(vm.hasSecret(name)) }
    Column(Modifier.padding(vertical = 6.dp)) {
        OutlinedTextField(
            value = value, onValueChange = { value = it },
            label = { Text(label + if (has) " (kayıtlı ✓)" else "") },
            placeholder = { Text(if (has) "Değiştirmek için yeni anahtar gir" else "Anahtarı yapıştır") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        Text(help, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { vm.saveSecret(name, value); has = value.isNotBlank(); value = "" }, enabled = value.isNotBlank()) { Text("Kaydet") }
            if (has) TextButton(onClick = { vm.saveSecret(name, ""); has = false }) { Text("Sil", color = RastoColors.Error) }
        }
    }
}

@Composable
fun AiSettingsScreen(vm: MainViewModel, nav: NavController) {
    val s by vm.settings.collectAsState()
    val test by vm.aiTest.collectAsState()
    var base by remember(s.aiProvider) { mutableStateOf(s.aiBaseUrl) }
    var model by remember(s.aiProvider) { mutableStateOf(s.aiModel) }
    SubPage("Yapay zekâ sağlayıcı", nav) {
        SectionCard {
            Column {
                Text(
                    "ROZA internet ve anahtar olmadan da yerel niyet motoruyla çalışır. Serbest konuşma, çok adımlı karmaşık istekler ve araştırma özetleri için bir yapay zekâ sağlayıcısı ekleyebilirsin. Anahtar telefonda şifreli saklanır, uygulamaya gömülü değildir.",
                    style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim
                )
                Picker("Sağlayıcı", s.aiProvider.label, AiProviderType.entries.toList(), { it.label }) { p -> vm.update { it.copy(aiProvider = p, aiBaseUrl = "", aiModel = "") } }
                if (s.aiProvider != AiProviderType.NONE) {
                    OutlinedTextField(base, { base = it }, label = { Text("Adres (boş = ${s.aiProvider.defaultBaseUrl.ifBlank { "gerekli" }})") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(model, { model = it }, label = { Text("Model (boş = ${s.aiProvider.defaultModel.ifBlank { "gerekli" }})") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                    TextButton(onClick = { vm.update { it.copy(aiBaseUrl = base.trim(), aiModel = model.trim()) } }) { Text("Adres ve modeli kaydet") }
                    KeyField(vm, SecureStore.AI_KEY, "API anahtarı", "Ücretsiz seçenek: Google AI Studio (Gemini) veya Groq anahtarı.")
                    Button(onClick = { vm.testAi() }) { Text("Bağlantıyı test et") }
                    test?.let { Text(it, modifier = Modifier.padding(top = 6.dp), color = if (it.startsWith("Başarılı")) RastoColors.Success else RastoColors.TextDim) }
                }
                SwitchRow("Basit komutlar önce yerelde", "Fener, ses, alarm gibi komutlar internete gitmeden anında yapılır", s.localFirst) { v -> vm.update { it.copy(localFirst = v) } }
            }
        }
        SectionTitle("İnternet araştırması")
        SectionCard {
            Column {
                Text("Anahtarsız: Google Haberler, Vikipedi, DuckDuckGo, Open-Meteo, Frankfurter. Daha iyi web sonuçları için isteğe bağlı:", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
                KeyField(vm, SecureStore.BRAVE_KEY, "Brave Search API anahtarı", "api.search.brave.com (ücretsiz katman var)")
                KeyField(vm, SecureStore.TAVILY_KEY, "Tavily API anahtarı", "tavily.com (ücretsiz katman var)")
                KeyField(vm, SecureStore.YOUTUBE_KEY, "YouTube Data API anahtarı", "İsteğe bağlı. Anahtarsız da şarkılar doğrudan açılır; anahtar yalnızca yedek yöntemdir.")
                var city by remember { mutableStateOf(s.defaultCity) }
                OutlinedTextField(city, { city = it }, label = { Text("Varsayılan şehir (hava durumu)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = { vm.update { it.copy(defaultCity = city.trim()) } }) { Text("Şehri kaydet") }
            }
        }
    }
}

@Composable
fun WakeWordScreen(vm: MainViewModel, nav: NavController) {
    val s by vm.settings.collectAsState()
    val model by vm.modelStatus.collectAsState()
    val heard by vm.heard.collectAsState()
    val det by vm.detections.collectAsState()
    val testing by vm.testing.collectAsState()
    LaunchedEffect(Unit) { vm.prepareModel() }
    SubPage("Wake word", nav) {
        SectionCard {
            Column {
                Text("Uyandırma motoru: Vosk (Türkçe küçük model, Apache-2.0)", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Tamamen cihaz üzerinde çalışır. Sessizlikte tanıyıcı uyur, yalnızca konuşma algılanınca \"Roza\" kelimesi aranır. Ses kaydedilmez, internete gönderilmez.",
                    style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim
                )
                Spacer(Modifier.height(8.dp))
                when (val m = model) {
                    is VoskModelManager.Status.Ready -> Text("Model hazır ✓", color = RastoColors.Success)
                    is VoskModelManager.Status.Preparing -> Text(m.message + if (m.progress >= 0) " %${(m.progress * 100).roundToInt()}" else "", color = RastoColors.Warning)
                    is VoskModelManager.Status.Error -> Text(m.message, color = RastoColors.Error)
                    VoskModelManager.Status.Missing -> {
                        Text("Model bu APK'da yok. İndirmek için (~35 MB) internet gerekir.", color = RastoColors.Warning)
                        Button(onClick = { vm.downloadModel() }) { Text("Türkçe modeli indir") }
                    }
                }
            }
        }
        SectionTitle("Hassasiyet")
        SectionCard {
            Column {
                Picker(
                    "Algılama", sensLabels[s.sensitivity.coerceIn(0, 3)],
                    listOf(0, 1, 2, 3), { sensLabels[it] }
                ) { v -> vm.update { it.copy(sensitivity = v) } }
                var vars by remember { mutableStateOf(s.wakeVariants) }
                OutlinedTextField(vars, { vars = it }, label = { Text("Ek telaffuz varyantları (virgülle)") }, modifier = Modifier.fillMaxWidth())
                Text("Örn: rasta, rastu. Test sırasında model senin \"Roza\"nu farklı yazıyorsa buraya ekle.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
                TextButton(onClick = { vm.update { it.copy(wakeVariants = vars) } }) { Text("Kaydet") }
                SwitchRow("Gürültü bastırma ve yankı engelleme", "Cihaz destekliyorsa açılır", s.noiseSuppression) { v -> vm.update { it.copy(noiseSuppression = v) } }
                SwitchRow("Ekran kapalıyken işlemciyi uyanık tut", "Sınırlı (30 dk yenilenen) PARTIAL_WAKE_LOCK. Kapatırsan bazı cihazlarda ekran kapalı dinleme durabilir.", s.keepCpuAwake) { v -> vm.update { it.copy(keepCpuAwake = v) } }
            }
        }
        SectionTitle("Sesimi öğret (önerilir)")
        SectionCard {
            Column {
                val learn by vm.learn.collectAsState()
                Text("ROZA \"Roza\" kelimesini senin sesinde nasıl duyduğunu öğrenir. 5 kez, bip sesinden sonra normal sesinle \"Roza\" de. Alçak sesle de tanıması için en etkili yöntem.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
                if (learn.isNotBlank()) Text(learn, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
                Button(onClick = { vm.learnWakeWord() }, modifier = Modifier.padding(top = 8.dp)) { Text("Sesimi öğret") }
            }
        }
        SectionTitle("Canlı test")
        SectionCard {
            Column {
                Text("\"Roza\" de ve modelin ne duyduğunu gör. Farklı uzaklıklardan ve tonlarda dene.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
                Spacer(Modifier.height(8.dp))
                Text(heard.ifBlank { "—" }, style = MaterialTheme.typography.titleMedium)
                Text("Algılama sayısı: $det", color = RastoColors.BlueSoft)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    if (!testing) Button(onClick = { vm.startWakeTest() }) { Text("Testi başlat") }
                    else OutlinedButton(onClick = { vm.stopWakeTest() }) { Text("Durdur") }
                    val word = heard.trim().split(' ').firstOrNull()?.takeIf { it.length in 3..8 && !heard.startsWith("✓") && !heard.startsWith("Hata") }
                    if (word != null) TextButton(onClick = { vm.addVariant(word) }) { Text("\"$word\" da ROZA sayılsın") }
                }
            }
        }
    }
}

@Composable
fun VoiceSettingsScreen(vm: MainViewModel, nav: NavController) {
    val s by vm.settings.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var voices by remember { mutableStateOf<List<android.speech.tts.Voice>>(emptyList()) }
    val engines = remember(s.ttsEngine) { vm.c.tts.engines() }
    LaunchedEffect(s.ttsEngine, s.language) {
        vm.c.tts.useEngine(s.ttsEngine)
        vm.c.tts.isReady()
        voices = vm.c.tts.voices(s.localeTag)
    }
    var rate by remember { mutableFloatStateOf(s.ttsRate) }
    var pitch by remember { mutableFloatStateOf(s.ttsPitch) }
    var vol by remember { mutableFloatStateOf(s.ttsVolume) }
    SubPage("Ses ve konuşma", nav) {
        SectionCard {
            Column {
                Picker("Dil", when (s.language) { "en" -> "English"; "ru" -> "Русский"; else -> "Türkçe" }, listOf("tr", "en", "ru"),
                    { when (it) { "en" -> "English"; "ru" -> "Русский"; else -> "Türkçe" } }) { l -> vm.update { it.copy(language = l) } }
                Text("Not: yerel komut motoru ve wake word Türkçe'dir; İngilizce/Rusça için yapay zekâ sağlayıcısı gerekir.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
                Picker("Ses tanıma", s.sttMode.label, SttMode.entries.toList(), { it.label }) { m -> vm.update { it.copy(sttMode = m) } }
            }
        }
        SectionTitle("Sesli cevap (Android TTS)")
        SectionCard {
            Column {
                Text("Konuşma hızı: ${"%.1f".format(rate)}x")
                Slider(rate, { rate = it }, valueRange = 0.5f..2f, onValueChangeFinished = { vm.update { it.copy(ttsRate = rate) } })
                Text("Ses tonu: ${"%.1f".format(pitch)}")
                Slider(pitch, { pitch = it }, valueRange = 0.5f..1.8f, onValueChangeFinished = { vm.update { it.copy(ttsPitch = pitch) } })
                Text("Ses seviyesi: %${(vol * 100).roundToInt()}")
                Slider(vol, { vol = it }, valueRange = 0.2f..1f, onValueChangeFinished = { vm.update { it.copy(ttsVolume = vol) } })
                Picker(
                    "Seslendirme motoru",
                    engines.firstOrNull { it.first == s.ttsEngine }?.second ?: "Telefonun varsayılanı",
                    listOf("" to "Telefonun varsayılanı") + engines, { it.second }
                ) { e -> vm.update { it.copy(ttsEngine = e.first, ttsVoice = "") } }
                val label = { v: android.speech.tts.Voice ->
                    val tags = buildList {
                        if (v.isNetworkConnectionRequired || v.name.contains("network")) add("internet · en doğal")
                        else if (v.quality >= android.speech.tts.Voice.QUALITY_HIGH) add("yüksek kalite")
                        if (v.features?.contains("notInstalled") == true) add("indirilmemiş")
                    }
                    v.name + if (tags.isEmpty()) "" else " (" + tags.joinToString(", ") + ")"
                }
                Picker("Ses", voices.firstOrNull { it.name == s.ttsVoice }?.let(label) ?: s.ttsVoice.ifBlank { "Varsayılan" },
                    listOf<android.speech.tts.Voice?>(null) + voices, { it?.let(label) ?: "Varsayılan" }) { v -> vm.update { it.copy(ttsVoice = v?.name ?: "") } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val i = android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (s.ttsEngine.isNotBlank()) i.setPackage(s.ttsEngine)
                        try { ctx.startActivity(i) } catch (_: Exception) {
                            try { ctx.startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
                        }
                    }) { Text("Ses paketleri") }
                }
                if (voices.isEmpty()) Text("Cihazdaki TTS motorunda bu dil için ses bulunamadı. Ayarlar > Metin okuma çıkışı'ndan Türkçe ses paketi indirebilirsin.", color = RastoColors.Warning, style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { vm.update { it.copy(ttsRate = rate, ttsPitch = pitch, ttsVolume = vol) }; vm.send("merhaba") }) { Text("Dene") }
            }
        }
        SectionTitle("Daha gerçekçi ses")
        SectionCard {
            Column {
                Text("1) Google ses motoru: \"Ses\" listesinde \"internet · en doğal\" yazan Türkçe sesi seç (en doğal Türkçe ses, internet ister).", style = MaterialTheme.typography.bodyMedium)
                Text("2) İnternetsiz yapay zekâ sesi: açık kaynak SherpaTTS uygulamasını kur, içinden Türkçe Piper sesini (fahrettin / fettah / dfki) indir, sonra yukarıda motor olarak SherpaTTS'i seç.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                OutlinedButton(onClick = {
                    try { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://f-droid.org/packages/org.woheller69.ttsengine/")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
                }, modifier = Modifier.padding(top = 6.dp)) { Text("SherpaTTS'i indir (F-Droid)") }
            }
        }
        SectionTitle("Davranış")
        SectionCard {
            Column {
                SwitchRow("Uyanınca \"Dinliyorum\" de", null, s.sayListening) { v -> vm.update { it.copy(sayListening = v) } }
                SwitchRow("Uyanınca kısa bip sesi", null, s.beepOnWake) { v -> vm.update { it.copy(beepOnWake = v) } }
                SwitchRow("Takip sorusunda tekrar dinle", "Soru sorduğunda \"Roza\" demeden cevap verebilirsin", s.followUp) { v -> vm.update { it.copy(followUp = v) } }
                SwitchRow("Konuşmayı \"Roza\" diyerek kes", "ROZA konuşurken seslenince susar ve yeni komutu dinler", s.bargeIn) { v -> vm.update { it.copy(bargeIn = v) } }
                SwitchRow("Yeni WhatsApp mesajlarını duyur", "ROZA açıkken", s.announceWhatsApp) { v -> vm.update { it.copy(announceWhatsApp = v) } }
                SwitchRow("Yabancı dildeki mesajları Türkçeye çevir", "Rusça, İngilizce vb. WhatsApp mesajlarını okurken Türkçesini de söyler", s.autoTranslateMessages) { v -> vm.update { it.copy(autoTranslateMessages = v) } }
                SwitchRow("Duyururken mesaj içeriğini de oku", "Kapalıyken yalnızca gönderen söylenir", s.readWhatsAppContent) { v -> vm.update { it.copy(readWhatsAppContent = v) } }
                SwitchRow("Sohbet ekranındaki cevapları seslendir", null, s.speakChatReplies) { v -> vm.update { it.copy(speakChatReplies = v) } }
                SwitchRow("Bluetooth kulaklık mikrofonunu kullan", "Kulaklık bağlıyken komutu kulaklığın mikrofonundan dinler. Müzik normal kalitede çalar; yalnızca komut söylerken birkaç saniye durur. (\"Roza\" kelimesi telefonun mikrofonundan duyulur ya da kulaklık tuşuna uzun bas.)", s.headsetMic) { v -> vm.update { it.copy(headsetMic = v) } }
                if (s.headsetMic) {
                    SwitchRow("\"Roza\" kelimesini de kulaklıktan duy", "Kulaklık bağlıyken ve müzik çalmıyorken telefon cepte olsa bile duyar. Müzik başlayınca otomatik olarak telefon mikrofonuna geçer, müzik bozulmaz. Kulaklığın şarjı biraz daha hızlı biter.", s.headsetWake) { v -> vm.update { it.copy(headsetWake = v) } }
                    if (s.headsetWake) SwitchRow("Müzik çalarken de kulaklıktan duy", "Açarsan müzik çalarken de \"Roza\"yu kulaklıktan duyar ama müzik telefon görüşmesi kalitesinde çalar (Bluetooth'un kendi sınırı).", s.headsetWakeMusic) { v -> vm.update { it.copy(headsetWakeMusic = v) } }
                }
                SwitchRow("Telefon açılınca başlatma bildirimi", "Android, mikrofon servisinin açılışta kendiliğinden başlamasına izin vermez; tek dokunuşla başlatman için bildirim gösterilir", s.bootPrompt) { v -> vm.update { it.copy(bootPrompt = v) } }
            }
        }
    }
}

@Composable
fun RoutinesScreen(vm: MainViewModel, nav: NavController) {
    val routines by vm.routines.collectAsState()
    var editing by remember { mutableStateOf<RoutineEntity?>(null) }
    SubPage("Hızlı işlemler ve rutinler", nav) {
        Text("Bir rutin, tek cümleyle birden fazla komutu sırayla çalıştırır. Örn. tetikleyici \"günaydın\" → saat kaç, bugün hava nasıl, günün haberleri.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        Button(onClick = { editing = RoutineEntity(name = "", trigger = "", commands = "") }, modifier = Modifier.padding(vertical = 8.dp)) { Text("Yeni rutin") }
        routines.forEach { r ->
            SectionCard(Modifier.padding(vertical = 4.dp)) {
                Column {
                    SwitchRow(r.name, "Tetikleyici: \"${r.trigger}\"", r.enabled) { v -> vm.saveRoutine(r.copy(enabled = v)) }
                    Text(r.commands, color = RastoColors.TextDim, style = MaterialTheme.typography.bodyMedium)
                    Row {
                        TextButton(onClick = { vm.send(r.trigger) }) { Text("Çalıştır") }
                        TextButton(onClick = { editing = r }) { Text("Düzenle") }
                        TextButton(onClick = { vm.deleteRoutine(r) }) { Text("Sil", color = RastoColors.Error) }
                    }
                }
            }
        }
        SectionTitle("Örnek komutlar")
        SectionCard {
            Column {
                listOf(
                    "Annemi ara, sonra da yarım saat sonrasına alarm kur",
                    "Angelica'ya seni özledim yaz",
                    "YouTube'da Rusça aşk şarkıları ara",
                    "Yarın sabah sekize alarm kur",
                    "Bugün dünyada neler oldu",
                    "100 dolar kaç TL",
                    "Kadıköy'e yol tarifi",
                    "PDF dosyalarımı bul",
                ).forEach { ex -> TextButton(onClick = { vm.send(ex) }) { Text(ex) } }
            }
        }
    }
    editing?.let { r ->
        var name by remember(r) { mutableStateOf(r.name) }
        var trig by remember(r) { mutableStateOf(r.trigger) }
        var cmds by remember(r) { mutableStateOf(r.commands) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (r.id == 0L) "Yeni rutin" else "Rutini düzenle") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text("Ad") }, singleLine = true)
                    OutlinedTextField(trig, { trig = it }, label = { Text("Sesli tetikleyici") }, singleLine = true)
                    OutlinedTextField(cmds, { cmds = it }, label = { Text("Komutlar (her satıra bir tane)") }, minLines = 3)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank() && trig.isNotBlank() && cmds.isNotBlank()) { vm.saveRoutine(r.copy(name = name.trim(), trigger = trig.trim(), commands = cmds.trim())); editing = null }
                }) { Text("Kaydet") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Vazgeç") } }
        )
    }
}


@Composable
fun MusicAppScreen(vm: MainViewModel, nav: NavController) {
    val s by vm.settings.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val apps = remember { com.rasto.assistant.tools.InstalledApps.youtubeHandlers(ctx) }
    SubPage("Müzik / YouTube uygulaması", nav) {
        Text(
            "\"… şarkısını aç\" dediğinde video hangi uygulamada açılsın? Telefonundaki YouTube linklerini açabilen uygulamalar aşağıda listelenir (ReVanced, NewPipe, LibreTube vb.).",
            style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim
        )
        Spacer(Modifier.height(8.dp))
        SectionCard {
            Column {
                ChoiceRow("Otomatik", "Resmî YouTube varsa o, yoksa bulunan ilk YouTube uygulaması", s.youtubePackage.isBlank()) {
                    vm.update { it.copy(youtubePackage = "") }
                }
                apps.forEach { a ->
                    ChoiceRow(a.label, a.pkg, s.youtubePackage == a.pkg) { vm.update { it.copy(youtubePackage = a.pkg) } }
                }
                if (apps.isEmpty()) Text("YouTube linklerini açabilen bir uygulama bulunamadı; şarkılar tarayıcıda açılır.", color = RastoColors.Warning)
            }
        }
        SectionTitle("Şarkı nerede çalsın?")
        SectionCard {
            Column {
                ChoiceRow("Otomatik (önerilen)", "Ekran açıkken seçtiğin YouTube uygulamasında; ekran kapalı/kilitliyse ya da uygulama açılamazsa ROZA kendi çalarında arka planda çalar", s.musicPlayer == 0) { vm.update { it.copy(musicPlayer = 0) } }
                ChoiceRow("Hep ROZA içinde (yalnızca ses)", "Video açılmaz; şarkı arka planda, ekran kapalıyken de çalar", s.musicPlayer == 1) { vm.update { it.copy(musicPlayer = 1) } }
                ChoiceRow("Hep YouTube uygulamasında", "Ekran kapalıyken Android uygulama açtırmadığı için çalmayabilir", s.musicPlayer == 2) { vm.update { it.copy(musicPlayer = 2) } }
            }
        }
        Button(onClick = { vm.send("Tarkan Şımarık şarkısını aç") }, modifier = Modifier.padding(top = 12.dp)) { Text("Dene: Tarkan – Şımarık") }
    }
}

@Composable
private fun ChoiceRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        }
    }
}

/** Uygulamalarım: iş türlerine göre kullanılacak uygulamalar */
@Composable
fun MyAppsScreen(vm: MainViewModel, nav: NavController) {
    val s by vm.settings.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    SubPage("Uygulamalarım", nav) {
        Text(
            "Her iş için hangi uygulamayı kullanayım? Sen bir uygulama adı söylemezsen buradaki seçimi kullanırım. " +
                "Adını söylersen (\"Netflix'te …\") o uygulamayı açarım.",
            style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim
        )
        Spacer(Modifier.height(8.dp))
        SectionCard {
            Column {
                com.rasto.assistant.control.MyApps.Category.entries.forEach { cat ->
                    val (v, chosen) = com.rasto.assistant.control.MyApps.resolve(ctx, s.defaultApps, cat)
                    val sub = (v?.let { com.rasto.assistant.control.MyApps.label(ctx, it) } ?: "Seçilmedi") + (if (!chosen && v != null) " (otomatik)" else "") + " · ${cat.hint}"
                    NavRow(Icons.Filled.Apps, cat.title, sub) { nav.navigate("settings/apps/${cat.key}") }
                }
            }
        }
    }
}

@Composable
fun MyAppPickScreen(vm: MainViewModel, nav: NavController, key: String) {
    val s by vm.settings.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val cat = com.rasto.assistant.control.MyApps.Category.entries.firstOrNull { it.key == key } ?: return
    val (top, rest) = remember(key) { com.rasto.assistant.control.MyApps.candidates(ctx, cat) }
    val current = com.rasto.assistant.control.MyApps.get(s.defaultApps, cat)
    var showAll by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    fun pick(v: String?) {
        vm.update { it.copy(defaultApps = com.rasto.assistant.control.MyApps.set(it.defaultApps, cat, v)) }
        nav.popBackStack()
    }
    SubPage(cat.title, nav) {
        Text("Örnek: ${cat.hint}", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        Spacer(Modifier.height(8.dp))
        SectionCard {
            Column {
                ChoiceRow("Otomatik", "Telefonda bulduğum uygun ilk uygulama", current == null) { pick(null) }
                if (cat == com.rasto.assistant.control.MyApps.Category.MUSIC)
                    ChoiceRow("YouTube (ROZA çalar)", "Şarkıyı YouTube'dan bulur; ekran kapalıyken de arka planda çalar", current == com.rasto.assistant.control.MyApps.YOUTUBE_FLOW) { pick(com.rasto.assistant.control.MyApps.YOUTUBE_FLOW) }
                if (cat == com.rasto.assistant.control.MyApps.Category.MESSAGE)
                    ChoiceRow("SMS (Mesajlar)", "Normal kısa mesaj", current == com.rasto.assistant.control.MyApps.SMS) { pick(com.rasto.assistant.control.MyApps.SMS) }
                top.forEach { a -> ChoiceRow(a.label, a.pkg, current == a.pkg) { pick(a.pkg) } }
                if (top.isEmpty()) Text("Bu tür için bildiğim bir uygulama telefonda yok; aşağıdan herhangi birini seçebilirsin.", color = RastoColors.TextDim)
            }
        }
        TextButton(onClick = { showAll = !showAll }, modifier = Modifier.padding(top = 8.dp)) {
            Text(if (showAll) "Diğer uygulamaları gizle" else "Diğer uygulamalardan seç (${rest.size})")
        }
        if (showAll) {
            OutlinedTextField(value = filter, onValueChange = { filter = it }, label = { Text("Uygulama ara") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            SectionCard {
                Column {
                    rest.filter { filter.isBlank() || it.label.contains(filter, ignoreCase = true) }.take(80).forEach { a ->
                        ChoiceRow(a.label, a.pkg, current == a.pkg) { pick(a.pkg) }
                    }
                }
            }
        }
    }
}
