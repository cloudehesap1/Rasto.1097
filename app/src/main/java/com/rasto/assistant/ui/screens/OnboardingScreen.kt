package com.rasto.assistant.ui.screens

import android.Manifest
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rasto.assistant.audio.AudioCapture
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.theme.RastoColors

/** İlk açılış: tanışma → izinler → sesini tanıt (5 kez "Roza") → bildirim çubuğu → uygulamalarım → giriş. */
object Onboarding {
    private const val PREFS = "rasto_setup"
    private const val KEY = "onboarding_v2"
    fun done(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun markDone(c: Context) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).putBoolean("done", true).apply()
    }
}

@Composable
fun OnboardingScreen(vm: MainViewModel, openAppPicker: (String) -> Unit, onFinish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = step > 0) { vm.cancelEnroll(); step-- }
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(RastoColors.Bg, Color(0xFF14080D), RastoColors.Bg))
        ).statusBarsPadding().navigationBarsPadding()
    ) {
        Column(Modifier.fillMaxSize()) {
            StepDots(step, 6, Modifier.align(Alignment.CenterHorizontally).padding(top = 16.dp))
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(380)) { it * dir / 3 } + fadeIn(tween(380))) togetherWith
                        (slideOutHorizontally(tween(300)) { -it * dir / 3 } + fadeOut(tween(250)))
                },
                modifier = Modifier.weight(1f), label = "onboarding"
            ) { s ->
                when (s) {
                    0 -> WelcomeStep { step = 1 }
                    1 -> PermissionStep { step = 2 }
                    2 -> VoiceStep(vm) { step = 3 }
                    3 -> TileStep { step = 4 }
                    4 -> AppsStep(vm, openAppPicker) { step = 5 }
                    else -> ReadyStep(vm, onFinish)
                }
            }
        }
    }
}

@Composable
private fun StepDots(current: Int, total: Int, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(total) { i ->
            val w by animateFloatAsState(if (i == current) 22f else 7f, tween(300), label = "dot")
            Box(
                Modifier.height(7.dp).width(w.dp).clip(CircleShape)
                    .background(if (i <= current) RastoColors.Rose else RastoColors.Outline)
            )
        }
    }
}

/** Nefes alan gül rengi halka ve ortasında ROZA. */
@Composable
private fun RozaOrb(size: Int = 180, active: Boolean = true) {
    val t = rememberInfiniteTransition(label = "orb")
    val pulse by t.animateFloat(0.94f, 1.04f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "p")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(9000)), label = "s")
    Box(Modifier.size(size.dp).scale(if (active) pulse else 1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2
            drawCircle(Brush.radialGradient(listOf(RastoColors.Rose.copy(alpha = 0.35f), Color.Transparent), center, r), r)
            drawArc(
                Brush.sweepGradient(listOf(RastoColors.Rose, RastoColors.Cyan, RastoColors.Rose), center),
                startAngle = spin, sweepAngle = 300f, useCenter = false,
                topLeft = Offset(center.x - r * 0.78f, center.y - r * 0.78f),
                size = androidx.compose.ui.geometry.Size(r * 1.56f, r * 1.56f),
                style = Stroke(width = r * 0.06f)
            )
            drawCircle(RastoColors.Surface, r * 0.62f)
        }
        Text("R O Z A", fontSize = (size / 9).sp, fontWeight = FontWeight.Light, letterSpacing = 3.sp, color = RastoColors.Text)
    }
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = RastoColors.Rose, contentColor = Color.White),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth().height(56.dp)
    ) { Text(text, style = MaterialTheme.typography.titleMedium) }
}

@Composable
private fun WelcomeStep(next: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Spacer(Modifier.weight(1f))
        RozaOrb(200)
        Spacer(Modifier.height(32.dp))
        Text("Merhaba!", style = MaterialTheme.typography.headlineMedium, color = RastoColors.Text)
        Text("Ben Roza, senin yardımcı asistanın.", style = MaterialTheme.typography.titleMedium, color = RastoColors.Rose, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Text(
            "\"Roza\" demen yeterli: arama yaparım, mesaj gönderirim, müzik ve dizi açarım, soruların cevaplarım, hatırlatırım.\n" +
                "Önemli işlerde (mesaj, arama, silme) her zaman önce sana sorarım.",
            style = MaterialTheme.typography.bodyLarge, color = RastoColors.TextDim, textAlign = TextAlign.Center
        )
        Spacer(Modifier.weight(1f))
        PrimaryButton("İleri", onClick = next)
    }
}

@Composable
private fun PermissionStep(next: () -> Unit) {
    val ctx = LocalContext.current
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { next() }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Text("İzinler", style = MaterialTheme.typography.headlineSmall, color = RastoColors.Text, modifier = Modifier.padding(top = 20.dp))
        Text(
            "Her izin tek bir iş için kullanılır. Mikrofon zorunlu, diğerleri o özelliği kullanmak istersen gerekli. Vermediğin izinlerde ROZA o işi yapamadığını açıkça söyler.",
            style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            PermissionCards(showAllButton = true)
        }
        PrimaryButton("İleri") {
            if (!AudioCapture.hasPermission(ctx)) micLauncher.launch(Manifest.permission.RECORD_AUDIO) else next()
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun VoiceStep(vm: MainViewModel, next: () -> Unit) {
    val ctx = LocalContext.current
    val e by vm.enroll.collectAsState()
    var hasMic by remember { mutableIntStateOf(if (AudioCapture.hasPermission(ctx)) 1 else 0) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) { hasMic = 1; vm.startEnroll() } }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Sesini tanıyayım", style = MaterialTheme.typography.headlineSmall, color = RastoColors.Text, modifier = Modifier.padding(top = 8.dp))
        Text(
            "Bip sesinden sonra 5 kez yalnızca \"Roza\" de. Başka bir kelime söyleme. Böylece senin söyleyişinde \"Roza\"nın nasıl duyulduğunu öğrenirim.",
            style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp)
        )
        Spacer(Modifier.weight(1f))
        Box(contentAlignment = Alignment.Center) {
            RozaOrb(190, active = e.running)
            if (e.running) Icon(Icons.Filled.Mic, null, tint = RastoColors.Rose, modifier = Modifier.size(28.dp).align(Alignment.BottomCenter).padding(bottom = 4.dp))
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(5) { i ->
                val on = i < e.count
                Box(
                    Modifier.size(18.dp).clip(CircleShape).background(if (on) RastoColors.Rose else Color.Transparent)
                        .border(1.5.dp, if (on) RastoColors.Rose else RastoColors.Outline, CircleShape)
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            e.message.ifBlank { "Hazır olduğunda \"Başla\"ya dokun." },
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            color = when { e.done -> RastoColors.Success; e.warn -> RastoColors.Warning; else -> RastoColors.Text }
        )
        if (e.heard.isNotBlank()) Text("Duyduğum: \"${e.heard}\"", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.weight(1f))
        when {
            e.done -> PrimaryButton("İleri", onClick = next)
            e.running -> TextButton(onClick = { vm.cancelEnroll() }) { Text("Durdur", color = RastoColors.TextDim) }
            else -> PrimaryButton(if (e.count > 0 || e.warn) "Tekrar dene" else "Başla") {
                if (hasMic == 1 || AudioCapture.hasPermission(ctx)) vm.startEnroll() else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        if (!e.done) TextButton(onClick = { vm.cancelEnroll(); next() }) { Text("Bu adımı geç", color = RastoColors.TextDim) }
    }
}

@Composable
private fun TileStep(next: () -> Unit) {
    val ctx = LocalContext.current
    var added by remember { mutableIntStateOf(if (com.rasto.assistant.service.QuickTile.added(ctx)) 1 else 0) }
    var manual by remember { mutableIntStateOf(if (com.rasto.assistant.service.QuickTile.canAsk) 0 else 1) }
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Bildirim çubuğuna ekle", style = MaterialTheme.typography.headlineSmall, color = RastoColors.Text, modifier = Modifier.padding(top = 8.dp))
        Text(
            "Bildirim panelini aşağı çektiğinde ROZA kutucuğu orada olsun: tek dokunuşla dinlemeyi aç ya da kapat.",
            style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp)
        )
        Spacer(Modifier.weight(1f))
        // Hızlı ayarlar panelinin küçük bir canlandırması
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(RastoColors.Surface)
                .border(1.dp, RastoColors.Outline, RoundedCornerShape(26.dp)).padding(16.dp)
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).width(40.dp).height(4.dp).clip(CircleShape).background(RastoColors.Outline))
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("Wi-Fi", "Bluetooth", "Fener").forEach { l ->
                    Box(Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(16.dp)).background(RastoColors.Surface2), contentAlignment = Alignment.Center) {
                        Text(l, style = MaterialTheme.typography.labelLarge, color = RastoColors.TextDim)
                    }
                }
                Box(
                    Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (added == 1) RastoColors.Rose else RastoColors.Rose.copy(alpha = 0.25f))
                        .border(1.5.dp, RastoColors.Rose, RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center
                ) { Text("ROZA", style = MaterialTheme.typography.labelLarge, color = Color.White, fontWeight = FontWeight.Bold) }
            }
        }
        Spacer(Modifier.height(18.dp))
        when {
            added == 1 -> Text("Eklendi ✓ Bildirim panelinde ROZA kutucuğu var.", style = MaterialTheme.typography.titleMedium, color = RastoColors.Success, textAlign = TextAlign.Center)
            manual == 1 -> Text(
                "Elle eklemek için: bildirim panelini iki kez aşağı çek → kalem (düzenle) simgesine dokun → ROZA kutucuğunu yukarıya sürükle.",
                style = MaterialTheme.typography.bodyMedium, color = RastoColors.Text, textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.weight(1f))
        if (added == 1) PrimaryButton("İleri", onClick = next)
        else {
            if (manual == 0) PrimaryButton("Bildirim çubuğuna ekle") {
                com.rasto.assistant.service.QuickTile.request(ctx) { r ->
                    when (r) { true -> added = 1; null -> manual = 1; false -> manual = 1 }
                }
            } else PrimaryButton("Ekledim, devam et", onClick = next)
            TextButton(onClick = next) { Text("Şimdilik geç", color = RastoColors.TextDim) }
        }
    }
}

@Composable
private fun AppsStep(vm: MainViewModel, openAppPicker: (String) -> Unit, next: () -> Unit) {
    val ctx = LocalContext.current
    val s by vm.settings.collectAsState()
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Text("Uygulamalarım", style = MaterialTheme.typography.headlineSmall, color = RastoColors.Text, modifier = Modifier.padding(top = 20.dp))
        Text(
            "Her iş için hangi uygulamayı açayım? Örneğin film için REC TV ya da Netflix, müzik için YouTube ya da Spotify. " +
                "Sonra \"Breaking Bad'i aç\" dediğinde seçtiğin uygulamada açarım. Bunu daha sonra Ayarlar → Uygulamalarım'dan da değiştirebilirsin.",
            style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            com.rasto.assistant.control.MyApps.Category.entries.forEach { cat ->
                val (v, chosen) = com.rasto.assistant.control.MyApps.resolve(ctx, s.defaultApps, cat)
                val label = v?.let { com.rasto.assistant.control.MyApps.label(ctx, it) } ?: "Seçilmedi"
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(RastoColors.Surface)
                        .border(1.dp, if (chosen) RastoColors.Rose.copy(alpha = 0.6f) else RastoColors.Outline, RoundedCornerShape(16.dp))
                        .clickable { openAppPicker(cat.key) }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(cat.title, style = MaterialTheme.typography.titleMedium, color = RastoColors.Text)
                        Text(label + if (!chosen && v != null) " (otomatik)" else "", style = MaterialTheme.typography.bodyMedium,
                            color = if (chosen) RastoColors.Rose else RastoColors.TextDim)
                    }
                    Text("Değiştir ›", style = MaterialTheme.typography.labelLarge, color = RastoColors.TextDim)
                }
            }
        }
        PrimaryButton("İleri", onClick = next)
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ReadyStep(vm: MainViewModel, onFinish: () -> Unit) {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.weight(1f))
        RozaOrb(170)
        Spacer(Modifier.height(28.dp))
        Text("Hazırız!", style = MaterialTheme.typography.headlineMedium, color = RastoColors.Text)
        Text(
            "Artık \"Roza\" de ve ne istediğini söyle.\nÖrneğin: \"Roza, yarın sabah 7'ye alarm kur\"",
            style = MaterialTheme.typography.bodyLarge, color = RastoColors.TextDim, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp)
        )
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(RastoColors.Surface)
                .border(1.dp, RastoColors.Rose.copy(alpha = 0.4f), RoundedCornerShape(18.dp)).padding(16.dp)
        ) {
            Text(
                "İpucu: Ana ekrandaki \"Yapay zekâyı indir\" düğmesiyle telefonda çalışan ücretsiz yapay zekâyı indir. Ne demek istediğini çok daha iyi anlarım; indirdikten sonra internet bile gerekmez.",
                style = MaterialTheme.typography.bodyMedium, color = RastoColors.Text
            )
        }
        Spacer(Modifier.weight(1f))
        PrimaryButton("ROZA'ya giriş yap") {
            Onboarding.markDone(ctx)
            if (AudioCapture.hasPermission(ctx)) vm.startService()
            onFinish()
        }
    }
}
