package com.rasto.assistant.ui.screens

import android.os.StatFs
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.rasto.assistant.ai.ondevice.OnDeviceAi
import com.rasto.assistant.ui.MainViewModel
import com.rasto.assistant.ui.components.SectionCard
import com.rasto.assistant.ui.components.SectionTitle
import com.rasto.assistant.ui.components.SwitchRow
import com.rasto.assistant.ui.theme.RastoColors

@Composable
fun OnDeviceAiScreen(vm: MainViewModel, nav: NavController) {
    val ctx = LocalContext.current
    val states by vm.onDeviceStates.collectAsState()
    val s by vm.settings.collectAsState()
    val test by vm.localTest.collectAsState()
    LaunchedEffect(Unit) { vm.c.onDevice.refresh() }
    val freeGb = try { StatFs((ctx.getExternalFilesDir(null) ?: ctx.filesDir).path).availableBytes / 1e9 } catch (_: Exception) { 0.0 }
    SubPage("Telefondaki yapay zekâ", nav) {
        SectionCard {
            Text(
                "Açık kaynak Qwen 2.5 modeli (Apache-2.0) telefonunun içinde çalışır: anahtar yok, ücret yok, indirdikten sonra internet bile gerekmez. " +
                    "Genel kültür sorularına cevap verir, internet arama sonuçlarını özetler, çeviri yapar. Komutları (fener, arama, alarm…) yine RASTO'nun hızlı komut motoru anlar.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        Text("Boş alan: ${"%.1f".format(freeGb)} GB · İndirmeyi Wi-Fi'da yapman önerilir.", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim, modifier = Modifier.padding(top = 8.dp))
        SectionTitle("Modeller")
        vm.c.onDevice.models.forEach { m ->
            val st = states[m.id] ?: OnDeviceAi.State.NotDownloaded
            SectionCard(Modifier.padding(vertical = 4.dp)) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (st is OnDeviceAi.State.Ready) RadioButton(selected = s.localModel == m.id || (s.localModel.isBlank() && vm.c.onDevice.readyModels().maxByOrNull { it.sizeMb }?.id == m.id), onClick = { vm.update { it.copy(localModel = m.id) } })
                        Column(Modifier.padding(start = 4.dp)) {
                            Text(m.title, style = MaterialTheme.typography.titleMedium)
                            Text("${m.description} · ${m.sizeMb} MB", style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    when (st) {
                        is OnDeviceAi.State.Ready -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("İndirildi ✓", color = RastoColors.Success, modifier = Modifier.padding(top = 12.dp))
                            TextButton(onClick = { vm.deleteLocal(m.id) }) { Text("Sil", color = RastoColors.Error) }
                        }
                        is OnDeviceAi.State.Downloading -> Column {
                            LinearProgressIndicator(progress = { st.progress }, modifier = Modifier.fillMaxWidth())
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("İndiriliyor %${(st.progress * 100).toInt()}", modifier = Modifier.weight(1f))
                                TextButton(onClick = { vm.cancelLocal(m.id) }) { Text("İptal") }
                            }
                            if (st.note.isNotBlank()) Text(st.note, style = MaterialTheme.typography.bodyMedium, color = if (st.direct) RastoColors.TextDim else RastoColors.Warning)
                            if (!st.direct) OutlinedButton(onClick = { vm.directLocal(m.id) }, modifier = Modifier.padding(top = 4.dp)) {
                                Text("Takıldıysa: RASTO kendisi indirsin (mobil veri de olur)")
                            }
                        }
                        is OnDeviceAi.State.Error -> Column {
                            Text(st.message, color = RastoColors.Error)
                            Button(onClick = { vm.directLocal(m.id) }) { Text("Tekrar dene") }
                        }
                        OnDeviceAi.State.NotDownloaded -> Button(onClick = { vm.downloadLocal(m.id) }, enabled = freeGb * 1000 > m.sizeMb * 1.2) { Text("İndir (${m.sizeMb} MB)") }
                    }
                }
            }
        }
        SectionCard(Modifier.padding(top = 8.dp)) {
            Column {
                SwitchRow("Telefondaki yapay zekâyı kullan", "Kapalıyken yalnızca internet aramasının en iyi cümlesi okunur", s.useOnDeviceAi) { v -> vm.update { it.copy(useOnDeviceAi = v) } }
                OutlinedButton(onClick = { vm.testLocal() }) { Text("Dene: \"Türkiye'nin başkenti neresi?\"") }
                test?.let { Text(it, modifier = Modifier.padding(top = 6.dp), color = if (it.startsWith("✓")) RastoColors.Success else RastoColors.TextDim) }
            }
        }
    }
}
