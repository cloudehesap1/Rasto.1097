package com.rasto.assistant.ui.screens

import android.Manifest
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.rasto.assistant.audio.AudioCapture
import com.rasto.assistant.audio.VoskModelManager
import com.rasto.assistant.core.AssistantState
import com.rasto.assistant.data.AiProviderType
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.RastoOrb
import com.rasto.assistant.ui.components.SectionCard
import com.rasto.assistant.ui.components.SectionTitle
import com.rasto.assistant.ui.components.StatusChip
import com.rasto.assistant.ui.theme.RastoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(vm: MainViewModel, nav: NavController) {
    val ctx = LocalContext.current
    val status by vm.status.collectAsState()
    val running by vm.serviceRunning.collectAsState()
    val level by vm.level.collectAsState()
    val settings by vm.settings.collectAsState()
    val model by vm.modelStatus.collectAsState()
    val messages by vm.messages.collectAsState()
    val commands by vm.commands.collectAsState()
    val busy by vm.busy.collectAsState()

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.startService() }

    val battery = remember(status.state) {
        val st = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        st?.let { (it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100) / maxOf(1, it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)) } ?: -1
    }
    val online = remember(status.state) { vm.online() }
    val shownState = if (running) status.state else AssistantState.DISABLED

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(18.dp))
        Text("RASTO", style = MaterialTheme.typography.displaySmall, color = RastoColors.Text)
        Text("Telefonunu yönet. Bilgiye ulaş. Sadece RASTO'ya seslen.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, textAlign = TextAlign.Center)

        Box(
            Modifier.size(280.dp).clickable(remember { MutableInteractionSource() }, indication = null) {
                if (!AudioCapture.hasPermission(ctx)) micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                else if (running) vm.c.controller.requestManualListen() else vm.listenOnce()
            },
            contentAlignment = Alignment.Center
        ) {
            RastoOrb(if (busy && !running) AssistantState.PROCESSING else shownState, level, Modifier.fillMaxSize())
        }
        Text(
            when {
                !running && busy -> "Dinliyor / düşünüyor…"
                !running -> "Kapalı"
                status.state == AssistantState.STANDBY && status.wakeReady -> "Hazır — \"Rasto\" de"
                status.state == AssistantState.STANDBY -> "Hazır — dinlemek için küreye dokun"
                status.state == AssistantState.PROCESSING && status.detail.isNotBlank() -> status.detail
                status.state == AssistantState.ERROR -> "Hata: ${status.detail}"
                else -> status.state.label
            },
            style = MaterialTheme.typography.titleMedium,
            color = if (status.state == AssistantState.ERROR && running) RastoColors.Error else RastoColors.BlueSoft
        )
        if (status.lastHeard.isNotBlank()) {
            Text("“${status.lastHeard}”", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                if (running) vm.stopService()
                else if (!AudioCapture.hasPermission(ctx)) micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                else vm.startService()
            },
            colors = ButtonDefaults.buttonColors(containerColor = if (running) RastoColors.Surface2 else RastoColors.Blue),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().height(54.dp)
        ) {
            Icon(Icons.Filled.PowerSettingsNew, null)
            Spacer(Modifier.width(8.dp))
            Text(if (running) "RASTO'yu durdur" else "RASTO'yu başlat (sürekli dinleme)")
        }

        Spacer(Modifier.height(14.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            StatusChip(Icons.Filled.Mic, if (running) "Mikrofon aktif" else "Mikrofon kapalı", running)
            StatusChip(
                Icons.Filled.Mic,
                when (model) { is VoskModelManager.Status.Ready -> "Wake word hazır"; is VoskModelManager.Status.Preparing -> "Model hazırlanıyor"; else -> "Wake word modeli yok" },
                model is VoskModelManager.Status.Ready
            )
            StatusChip(Icons.Filled.SmartToy, if (settings.aiProvider == AiProviderType.NONE) "Yapay zekâ: yerel" else "Yapay zekâ: ${settings.aiProvider.label}", if (settings.aiProvider == AiProviderType.NONE) null else true)
            StatusChip(Icons.Filled.Wifi, if (online) "İnternet var" else "İnternet yok", online)
            StatusChip(Icons.Filled.BatteryFull, "Pil %$battery", battery > 20)
        }

        SectionTitle("Hızlı işlemler", Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            QuickAction(Icons.Filled.FlashlightOn, "Fener") { vm.send("feneri aç") }
            QuickAction(Icons.Filled.VolumeDown, "Sesi kıs") { vm.send("sesi kıs") }
            QuickAction(Icons.Filled.WbSunny, "Hava") { vm.send("bugün hava nasıl") }
            QuickAction(Icons.Filled.Newspaper, "Haberler") { vm.send("günün haberleri") }
            QuickAction(Icons.Filled.Chat, "Son mesaj") { vm.send("son WhatsApp mesajımı oku") }
            QuickAction(Icons.Filled.BatteryFull, "Pil") { vm.send("pil durumu") }
            QuickAction(Icons.Filled.Alarm, "Rutinler") { nav.navigate("settings/routines") }
            QuickAction(Icons.Filled.Cloud, "Döviz") { vm.send("döviz kurları") }
        }

        if (status.lastReply.isNotBlank()) {
            SectionTitle("Son cevap", Modifier.fillMaxWidth())
            SectionCard { Text(status.lastReply, style = MaterialTheme.typography.bodyLarge) }
        }

        SectionTitle("Son konuşmalar", Modifier.fillMaxWidth())
        SectionCard {
            Column {
                val recent = messages.take(6).reversed()
                if (recent.isEmpty()) Text("Henüz konuşma yok. \"Rasto, feneri aç\" diyerek başlayabilirsin.", color = RastoColors.TextDim)
                recent.forEach { m ->
                    Text(
                        (if (m.role == "user") "Sen: " else "RASTO: ") + m.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (m.role == "user") RastoColors.BlueSoft else RastoColors.Text,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(vertical = 3.dp)
                    )
                }
                OutlinedButton(onClick = { nav.navigate("chat") }, modifier = Modifier.padding(top = 8.dp)) { Text("Sohbete git") }
            }
        }

        if (commands.isNotEmpty()) {
            SectionTitle("Son komutlar", Modifier.fillMaxWidth())
            SectionCard {
                Column {
                    commands.take(4).forEach { cmd ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(if (cmd.success) RastoColors.Success else RastoColors.Error))
                            Spacer(Modifier.width(8.dp))
                            Text(cmd.input, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun QuickAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .width(76.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(RastoColors.Surface)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = RastoColors.BlueSoft)
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}
