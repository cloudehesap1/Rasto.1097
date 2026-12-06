package com.rasto.assistant.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.rasto.assistant.audio.AudioCapture
import com.rasto.assistant.data.MemoryFactEntity
import com.rasto.assistant.data.NoteEntity
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.SectionCard
import com.rasto.assistant.ui.theme.RastoColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val fmt = SimpleDateFormat("d MMM HH:mm", Locale("tr", "TR"))

@Composable
fun ChatScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val messages by vm.messages.collectAsState()
    val busy by vm.busy.collectAsState()
    val status by vm.status.collectAsState()
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.listenOnce() }
    val ordered = messages.reversed()
    LaunchedEffect(ordered.size) { if (ordered.isNotEmpty()) list.animateScrollToItem(ordered.size - 1) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sohbet", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = { vm.clearConversation() }) { Icon(Icons.Filled.DeleteSweep, "Temizle", tint = RastoColors.TextDim) }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ordered.isEmpty()) item {
                SectionCard { Text("Yaz ya da mikrofona dokunup konuş. Örn: \"yarın sabah sekize alarm kur\", \"yapay zekâdaki son gelişmeleri araştır\".", color = RastoColors.TextDim) }
            }
            items(ordered, key = { it.id }) { m ->
                val mine = m.role == "user"
                Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    Column(
                        Modifier.widthIn(max = 320.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (mine) RastoColors.BlueDim else RastoColors.Surface)
                            .padding(12.dp)
                    ) {
                        Text(m.text, style = MaterialTheme.typography.bodyLarge)
                        m.sources?.lines()?.filter { it.contains("|") }?.take(6)?.forEach { line ->
                            val (title, url) = line.split("|", limit = 2)
                            Text(
                                "↗ $title", style = MaterialTheme.typography.bodyMedium, color = RastoColors.BlueSoft,
                                textDecoration = TextDecoration.Underline,
                                modifier = Modifier.padding(top = 4.dp).clickable {
                                    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                                }
                            )
                        }
                        Text(fmt.format(Date(m.createdAt)), style = MaterialTheme.typography.labelSmall, color = RastoColors.TextDim, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            if (busy) item { Text(if (status.lastHeard.isNotBlank()) "“${status.lastHeard}” …" else "Düşünüyor…", color = RastoColors.TextDim, modifier = Modifier.padding(8.dp)) }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input, onValueChange = { input = it },
                placeholder = { Text("RASTO'ya yaz…") },
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(16.dp), maxLines = 4
            )
            IconButton(onClick = {
                if (!AudioCapture.hasPermission(ctx)) mic.launch(Manifest.permission.RECORD_AUDIO) else vm.listenOnce()
            }) { Icon(Icons.Filled.Mic, "Konuş", tint = RastoColors.BlueSoft) }
            IconButton(onClick = { vm.send(input); input = "" }, enabled = input.isNotBlank() && !busy) {
                Icon(Icons.Filled.Send, "Gönder", tint = if (input.isNotBlank()) RastoColors.Blue else RastoColors.TextDim)
            }
        }
    }
}

@Composable
fun HistoryScreen(vm: MainViewModel) {
    val commands by vm.commands.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Komut geçmişi", style = MaterialTheme.typography.headlineSmall)
                Text("${commands.size} komut · başarı %${if (commands.isEmpty()) 0 else commands.count { it.success } * 100 / commands.size}", color = RastoColors.TextDim, style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = { vm.clearHistory() }) { Icon(Icons.Filled.DeleteSweep, "Temizle", tint = RastoColors.TextDim) }
        }
        LazyColumn(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(commands, key = { it.id }) { cmd ->
                SectionCard {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(if (cmd.success) RastoColors.Success else RastoColors.Error))
                            Spacer(Modifier.size(8.dp))
                            Text(cmd.input, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        }
                        Text(cmd.response, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, maxLines = 3)
                        Text(
                            "${fmt.format(Date(cmd.createdAt))} · ${cmd.engine} · ${cmd.durationMs} ms" + if (cmd.tools.isNotBlank()) " · ${cmd.tools}" else "",
                            style = MaterialTheme.typography.labelSmall, color = RastoColors.TextDim, modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MemoryScreen(vm: MainViewModel) {
    var tab by remember { mutableIntStateOf(0) }
    val facts by vm.facts.collectAsState()
    val notes by vm.notes.collectAsState()
    val reminders by vm.reminders.collectAsState()
    var editFact by remember { mutableStateOf<MemoryFactEntity?>(null) }
    var editNote by remember { mutableStateOf<NoteEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmWipe by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Kişisel hafıza", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { adding = true }) { Text("Ekle") }
            TextButton(onClick = { confirmWipe = true }) { Text("Tümünü sil", color = RastoColors.Error) }
        }
        TabRow(selectedTabIndex = tab, containerColor = RastoColors.Bg) {
            listOf("Bilgiler", "Notlar", "Hatırlatıcılar").forEachIndexed { i, t ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
            }
        }
        LazyColumn(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (tab) {
                0 -> {
                    if (facts.isEmpty()) item { Text("\"Rasto, benim sevdiğim müzik türü Slav müziği\" gibi söylediklerin burada saklanır. Rehber takma adı için: annem = Rehberdeki İsim", color = RastoColors.TextDim) }
                    items(facts, key = { it.id }) { f ->
                        SectionCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.text, style = MaterialTheme.typography.bodyLarge)
                                    Text(f.category, style = MaterialTheme.typography.labelSmall, color = RastoColors.TextDim)
                                }
                                IconButton(onClick = { editFact = f }) { Icon(Icons.Filled.Edit, "Düzenle", tint = RastoColors.TextDim) }
                                IconButton(onClick = { vm.deleteFact(f) }) { Icon(Icons.Filled.Delete, "Sil", tint = RastoColors.TextDim) }
                            }
                        }
                    }
                }
                1 -> {
                    if (notes.isEmpty()) item { Text("\"Rasto, not al: yarın ekmek al\" diyerek not ekleyebilirsin.", color = RastoColors.TextDim) }
                    items(notes, key = { it.id }) { n ->
                        SectionCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(n.text, style = MaterialTheme.typography.bodyLarge)
                                    Text(fmt.format(Date(n.createdAt)), style = MaterialTheme.typography.labelSmall, color = RastoColors.TextDim)
                                }
                                IconButton(onClick = { editNote = n }) { Icon(Icons.Filled.Edit, "Düzenle", tint = RastoColors.TextDim) }
                                IconButton(onClick = { vm.deleteNote(n) }) { Icon(Icons.Filled.Delete, "Sil", tint = RastoColors.TextDim) }
                            }
                        }
                    }
                }
                else -> {
                    if (reminders.isEmpty()) item { Text("\"Rasto, 20 dakika sonra ilacımı hatırlat\" diyebilirsin.", color = RastoColors.TextDim) }
                    items(reminders, key = { it.id }) { r ->
                        SectionCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(r.text, style = MaterialTheme.typography.bodyLarge, textDecoration = if (r.done) TextDecoration.LineThrough else null)
                                    Text(fmt.format(Date(r.triggerAt)) + if (r.done) " · tamamlandı" else "", style = MaterialTheme.typography.labelSmall, color = RastoColors.TextDim)
                                }
                                IconButton(onClick = { vm.deleteReminder(r) }) { Icon(Icons.Filled.Delete, "Sil", tint = RastoColors.TextDim) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (adding) {
        TextDialog(if (tab == 1) "Yeni not" else "Yeni bilgi", "", onDismiss = { adding = false }) { t ->
            if (tab == 1) vm.addNote(t) else vm.addFact(t, if (t.contains("=")) "takma_ad" else "genel")
            adding = false
        }
    }
    editFact?.let { f -> TextDialog("Bilgiyi düzenle", f.text, onDismiss = { editFact = null }) { vm.updateFact(f.copy(text = it)); editFact = null } }
    editNote?.let { n -> TextDialog("Notu düzenle", n.text, onDismiss = { editNote = null }) { vm.updateNote(n.copy(text = it)); editNote = null } }
    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("Bütün hafıza silinsin mi?") },
            text = { Text("Bilgiler, notlar, hatırlatıcılar ve konuşma bağlamı kalıcı olarak silinir.") },
            confirmButton = { TextButton(onClick = { vm.clearMemory(); confirmWipe = false }) { Text("Sil", color = RastoColors.Error) } },
            dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("Vazgeç") } }
        )
    }
}

@Composable
fun TextDialog(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { if (text.isNotBlank()) onSave(text.trim()) }) { Text("Kaydet") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } }
    )
}
