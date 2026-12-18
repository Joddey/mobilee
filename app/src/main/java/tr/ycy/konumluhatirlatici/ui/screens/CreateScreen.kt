package tr.ycy.konumluhatirlatici.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import kotlinx.coroutines.delay
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.ui.CreateViewModel
import tr.ycy.konumluhatirlatici.ui.MainViewModel

private val EXAMPLES = listOf(
    "Markete uğrayınca süt al",
    "Cuma eczaneye uğrayınca annemin ilaçlarını al",
    "Okula varınca hocaya ödevi teslim et",
    "Her cumartesi fırına gidince ekmek al",
    "İşten çıkarken kargoyu almayı unutma",
)

@Composable
fun CreateScreen(nav: NavController, prefill: String?, vm: CreateViewModel = viewModel(), main: MainViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val places by main.places.collectAsStateWithLifecycle()

    LaunchedEffect(prefill) { if (prefill != null) vm.prefill(prefill) }
    LaunchedEffect(s.saved) {
        if (s.saved) { delay(if (s.savedWarning != null) 3500 else 900); nav.popBackStack() }
    }

    Scaffold(topBar = { BackBar("Yeni hatırlatma", nav) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ---- 1. Doğal dil girişi
            OutlinedTextField(
                value = s.text, onValueChange = vm::setText, modifier = Modifier.fillMaxWidth(),
                label = { Text("Hatırlatmanı günlük dille yaz") },
                placeholder = { Text("Markete uğrayınca süt al") }, minLines = 2,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EXAMPLES.forEach { ex -> SuggestionChip(onClick = { vm.setText(ex) }, label = { Text(ex) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = vm::parseWithEvren, enabled = !s.loading) {
                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                    Text("  EVREN ile çözümle")
                }
                TextButton(onClick = { vm.setManual(!s.manual) }) { Text(if (s.manual) "Formu gizle" else "Elle oluştur") }
                if (s.loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }

            s.error?.let {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }

            if (s.manual && s.valid == null) ManualForm(initialTask = s.text, onSubmit = vm::manualSubmit)

            // ---- 2. EVREN'in ham JSON yanıtı (sunumda gösterilir)
            s.rawJson?.let { raw ->
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Text(if (s.mockAi) "EVREN yanıtı (proxy MOCK modunda)" else "EVREN yanıtı (JSON)",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(raw.trim(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            // ---- 3. Doğrulanmış sonuç ve hedef yerler
            s.valid?.let { v ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(v.task, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("Yer: ${listOfNotNull(v.placeName, v.placeType).joinToString(" / ")}")
                        Text("Gün: ${Days.display(v.day)}${if (v.recurring) " (her hafta)" else ""}")
                        Text("Tetikleme: ${if (v.trigger == Reminder.TRIGGER_EXIT) "yerden çıkınca" else "yere varınca"}")
                    }
                }
                s.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

                s.candidates.forEachIndexed { i, c ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.toggle(i) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = i in s.selected, onCheckedChange = { vm.toggle(i) })
                        Column(Modifier.weight(1f)) {
                            Text(c.name)
                            Text(
                                listOfNotNull(
                                    c.distanceM?.let { LocationHelper.formatDistance(it) },
                                    when (c.source) { "osm" -> "OpenStreetMap"; "kayitli" -> "kayıtlı yer"; else -> "anlık konum" },
                                    "yarıçap ${c.radiusM.toInt()} m",
                                ).joinToString(" • "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = vm::addCurrentLocation) {
                        Icon(Icons.Default.MyLocation, null, Modifier.size(18.dp)); Text("  Şu anki konum")
                    }
                    var open by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { open = true }, enabled = places.isNotEmpty()) {
                            Icon(Icons.Default.Place, null, Modifier.size(18.dp)); Text("  Kayıtlı yer")
                        }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            places.forEach { p ->
                                DropdownMenuItem(text = { Text("${p.name} (${p.type})") }, onClick = { vm.addSaved(p); open = false })
                            }
                        }
                    }
                }

                Button(
                    onClick = vm::save, enabled = s.selected.isNotEmpty() && !s.saved,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (s.selected.size > 1) "Kaydet (${s.selected.size} noktada bölge kur)" else "Kaydet ve bölgeyi kur") }
            }

            if (s.saved) {
                Text(s.savedWarning ?: "✓ Hatırlatma kuruldu. O yere vardığında haber vereceğim.",
                    color = if (s.savedWarning != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ManualForm(initialTask: String, onSubmit: (String, String, String?, String, Boolean) -> Unit) {
    var task by rememberSaveable { mutableStateOf(initialTask) }
    var type by rememberSaveable { mutableStateOf("market") }
    var day by rememberSaveable { mutableStateOf<String?>(null) }
    var trigger by rememberSaveable { mutableStateOf(Reminder.TRIGGER_ENTER) }
    var recurring by rememberSaveable { mutableStateOf(false) }

    Card {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Elle oluştur (yapay zekâ gerekmez)", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(task, { task = it }, label = { Text("Görev") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Picker("Yer türü", PLACE_TYPES, type) { type = it }
                Picker("Gün", listOf("Her gün") + Days.names, Days.display(day)) { day = Days.normalize(it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(trigger == Reminder.TRIGGER_ENTER, { trigger = Reminder.TRIGGER_ENTER }, { Text("Varınca") })
                FilterChip(trigger == Reminder.TRIGGER_EXIT, { trigger = Reminder.TRIGGER_EXIT }, { Text("Çıkınca") })
                FilterChip(recurring, { recurring = !recurring }, { Text("Tekrarla") })
            }
            Button(onClick = { onSubmit(task, type, day, trigger, recurring) }, enabled = task.isNotBlank()) { Text("Yer seçimine geç") }
        }
    }
}

@Composable
fun Picker(label: String, options: List<String>, selected: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label: $selected") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { onSelect(o); open = false }) }
        }
    }
}
