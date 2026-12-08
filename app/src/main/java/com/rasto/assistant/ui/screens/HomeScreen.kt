package com.rasto.assistant.ui.screens

import android.Manifest
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.rasto.assistant.audio.AudioCapture
import com.rasto.assistant.core.AssistantState
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.JarvisCore
import com.rasto.assistant.ui.theme.RastoColors

private val quick = listOf(
    "Hava durumu" to "bugün hava nasıl",
    "Bugün neler var" to "bugün neler var",
    "Bildirimler" to "bildirimlerimi oku",
    "Son WhatsApp" to "son WhatsApp mesajımı oku",
    "Haberler" to "günün haberleri",
    "Fener" to "feneri aç",
    "Döviz" to "döviz kurları",
    "Pil" to "pil durumu",
)

@Composable
fun HomeScreen(vm: MainViewModel, nav: NavController) {
    val ctx = LocalContext.current
    val status by vm.status.collectAsState()
    val running by vm.serviceRunning.collectAsState()
    val level by vm.level.collectAsState()
    val settings by vm.settings.collectAsState()
    val busy by vm.busy.collectAsState()
    val onDevice by vm.c.onDevice.states.collectAsState()
    var input by remember { mutableStateOf("") }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.startService() }
    val battery = remember(status.state, busy) {
        val st = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        st?.let { (it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100) / maxOf(1, it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)) } ?: -1
    }
    val online = remember(status.state, busy) { vm.online() }
    val shown = when {
        busy && !running -> AssistantState.PROCESSING
        running -> status.state
        else -> AssistantState.DISABLED
    }
    val aiLabel = when {
        onDevice.values.any { it is com.rasto.assistant.ai.ondevice.OnDeviceAi.State.Ready } && settings.useOnDeviceAi -> "AI: cihaz"
        else -> "AI: yerel"
    }
    val stateText = when {
        !running && busy -> "DÜŞÜNÜYOR"
        !running -> "UYKU MODU"
        status.state == AssistantState.STANDBY -> if (status.wakeReady) "BEKLEMEDE · \"ROZA\" DE" else "BEKLEMEDE"
        status.state == AssistantState.PROCESSING && status.detail.isNotBlank() -> status.detail.uppercase()
        status.state == AssistantState.ERROR -> "HATA"
        else -> status.state.label.uppercase()
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        // Üst şerit
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("R O Z A", style = MaterialTheme.typography.titleLarge.copy(letterSpacing = 4.sp, fontWeight = FontWeight.Light), color = RastoColors.Text)
                    Box(Modifier.padding(start = 6.dp).size(6.dp).clip(CircleShape).background(RastoColors.Rose))
                }
                Text("KİŞİSEL YAPAY ZEKÂ", style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 3.sp), color = RastoColors.RoseDim)
            }
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .border(1.dp, if (running) RastoColors.Cyan else RastoColors.Outline, CircleShape)
                    .background(if (running) RastoColors.Cyan.copy(alpha = 0.12f) else Color.Transparent)
                    .clickable {
                        if (running) vm.stopService()
                        else if (!AudioCapture.hasPermission(ctx)) micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        else vm.startService()
                    },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Filled.PowerSettingsNew, "Sürekli dinleme", tint = if (running) RastoColors.Cyan else RastoColors.TextDim) }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            GemmaBanner(vm, nav)
            // Sistem durumu
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Hud(if (running) Icons.Filled.Mic else Icons.Filled.MicOff, if (running) "MİKROFON" else "MİK. KAPALI", running)
                Hud(Icons.Filled.Wifi, if (online) "İNTERNET" else "İNTERNET YOK", online)
                Hud(Icons.Filled.BatteryFull, "%$battery", battery > 20)
                Hud(Icons.Filled.SmartToy, aiLabel.uppercase(), true)
            }
            // Çekirdek
            Box(
                Modifier.padding(top = 8.dp).size(300.dp).clickable(remember { MutableInteractionSource() }, indication = null) {
                    if (!AudioCapture.hasPermission(ctx)) micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    else if (running) vm.c.controller.requestManualListen() else vm.listenOnce()
                },
                contentAlignment = Alignment.Center
            ) { JarvisCore(shown, level, Modifier.fillMaxSize()) }
            Text(stateText, style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 3.sp, fontFamily = FontFamily.Monospace),
                color = if (shown == AssistantState.ERROR) RastoColors.Error else RastoColors.Cyan)
            if (status.state == AssistantState.ERROR && status.detail.isNotBlank() && running) {
                Text(status.detail, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
            }
            // Konuşma metni
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                AnimatedVisibility(status.lastHeard.isNotBlank(), enter = fadeIn(), exit = fadeOut()) {
                    Text("› ${status.lastHeard}", style = MaterialTheme.typography.bodyLarge, color = RastoColors.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                AnimatedVisibility(status.lastReply.isNotBlank(), enter = fadeIn(), exit = fadeOut()) {
                    Box(
                        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp))
                            .border(1.dp, RastoColors.Cyan.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                            .background(RastoColors.Surface.copy(alpha = 0.7f)).clickable { nav.navigate("chat") }.padding(14.dp)
                    ) { Text(status.lastReply, style = MaterialTheme.typography.bodyLarge, color = RastoColors.Text, maxLines = 6, overflow = TextOverflow.Ellipsis) }
                }
                if (!running && status.lastReply.isBlank()) {
                    Text(
                        "Sağ üstteki güç tuşuyla sürekli dinlemeyi aç ve \"Roza\" de. Ya da çekirdeğe dokun / aşağıya yaz.",
                        style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            // Hızlı işlemler
            LazyRow(Modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(quick) { (label, cmd) ->
                    Box(
                        Modifier.clip(RoundedCornerShape(20.dp)).border(1.dp, RastoColors.Outline, RoundedCornerShape(20.dp))
                            .clickable { vm.send(cmd) }.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) { Text(label, style = MaterialTheme.typography.labelLarge, color = RastoColors.Text) }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Yazarak konuş
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.navigate("chat") }) { Icon(Icons.Filled.Chat, "Konuşma geçmişi", tint = RastoColors.TextDim) }
            OutlinedTextField(
                value = input, onValueChange = { input = it }, placeholder = { Text("ROZA'ya yaz…") },
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp), singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = RastoColors.Cyan, unfocusedBorderColor = RastoColors.Outline)
            )
            IconButton(onClick = { if (input.isNotBlank()) { vm.send(input); input = "" } else if (AudioCapture.hasPermission(ctx)) vm.listenOnce() else micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) {
                Icon(if (input.isNotBlank()) Icons.Filled.Send else Icons.Filled.Mic, "Gönder", tint = RastoColors.Cyan)
            }
        }
    }
}

@Composable
private fun Hud(icon: ImageVector, label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(if (ok) RastoColors.Cyan else RastoColors.Error))
        Spacer(Modifier.width(4.dp))
        Icon(icon, null, tint = RastoColors.TextDim, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(3.dp))
        Text(label, fontSize = 9.sp, letterSpacing = 1.sp, fontFamily = FontFamily.Monospace, color = RastoColors.TextDim)
    }
}

/** Gemma 4 indirilmediyse en üstte: indirmeye teşvik eden kart (indirme sürerken ilerleme). */
@Composable
private fun GemmaBanner(vm: MainViewModel, nav: NavController) {
    val states by vm.c.onDevice.states.collectAsState()
    val G = com.rasto.assistant.ai.ondevice.OnDeviceAi.GEMMA
    val st = states[G] ?: com.rasto.assistant.ai.ondevice.OnDeviceAi.State.NotDownloaded
    if (st is com.rasto.assistant.ai.ondevice.OnDeviceAi.State.Ready) return
    val size = vm.c.onDevice.models.firstOrNull { it.id == G }?.sizeMb ?: 2580
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(18.dp))
            .background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(RastoColors.Rose.copy(alpha = 0.22f), RastoColors.Cyan.copy(alpha = 0.10f))))
            .border(1.dp, RastoColors.Rose.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
            .clickable { nav.navigate("settings/ondevice") }.padding(14.dp)
    ) {
        Text("ROZA'yı akıllandır: Gemma 4'ü indir", style = MaterialTheme.typography.titleMedium, color = RastoColors.Text)
        Text(
            "Google'ın ücretsiz yapay zekâsı telefonunda çalışır: ne demek istediğini anlar, sorularını cevaplar, mesaj yazar. Hesap ve anahtar gerekmez; indirdikten sonra internetsiz çalışır.",
            style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, modifier = Modifier.padding(top = 2.dp)
        )
        when (st) {
            is com.rasto.assistant.ai.ondevice.OnDeviceAi.State.Downloading -> {
                androidx.compose.material3.LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp), color = RastoColors.Rose)
                Text("İndiriliyor %${(st.progress * 100).toInt()}" + if (st.note.isNotBlank()) " · ${st.note}" else "", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, modifier = Modifier.padding(top = 4.dp))
            }
            is com.rasto.assistant.ai.ondevice.OnDeviceAi.State.Error -> {
                Text(st.message, style = MaterialTheme.typography.bodyMedium, color = RastoColors.Error, modifier = Modifier.padding(top = 6.dp))
                androidx.compose.material3.Button(onClick = { vm.directLocal(G) }, modifier = Modifier.padding(top = 6.dp),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = RastoColors.Rose, contentColor = Color.White)) { Text("Tekrar dene") }
            }
            else -> androidx.compose.material3.Button(
                onClick = { vm.downloadLocal(G) }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = RastoColors.Rose, contentColor = Color.White),
                shape = RoundedCornerShape(14.dp)
            ) { Text("Gemma 4'ü indir (${"%.1f".format(size / 1000.0)} GB, ücretsiz)") }
        }
    }
}
