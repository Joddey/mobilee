package tr.ycy.konumluhatirlatici.ui.screens

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.google.gson.Gson
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.ReminderWithTargets
import tr.ycy.konumluhatirlatici.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(nav: NavController, vm: MainViewModel = viewModel()) {
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    val suggestions by vm.suggestions.collectAsStateWithLifecycle()
    val sugStatus by vm.suggestionStatus.collectAsStateWithLifecycle()
    val logs by vm.logs.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    val trackingOn by tr.ycy.konumluhatirlatici.tracking.PoiStore.running.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Konumlu Hatırlatıcı") },
                actions = {
                    IconButton(onClick = { nav.navigate("map") }) { Icon(Icons.Default.Map, "Harita") }
                    IconButton(onClick = { nav.navigate("places") }) { Icon(Icons.Default.Place, "Yerlerim") }
                    IconButton(onClick = { nav.navigate("settings") }) { Icon(Icons.Default.Settings, "Ayarlar") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Diğer") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Yöntem karşılaştırma") }, leadingIcon = { Icon(Icons.Default.Timeline, null) },
                                onClick = { menu = false; nav.navigate("compare") })
                            DropdownMenuItem(text = { Text("Simülasyon (sunum)") }, leadingIcon = { Icon(Icons.Default.SportsEsports, null) },
                                onClick = { menu = false; nav.navigate("sim") })
                            DropdownMenuItem(text = { Text("Demo modu") }, leadingIcon = { Icon(Icons.Default.Science, null) },
                                onClick = { menu = false; nav.navigate("demo") })
                            DropdownMenuItem(text = { Text("Sensör testi") }, leadingIcon = { Icon(Icons.Default.Sensors, null) },
                                onClick = { menu = false; nav.navigate("sensors") })
                            DropdownMenuItem(text = { Text("İzinler") }, leadingIcon = { Icon(Icons.Default.Warning, null) },
                                onClick = { menu = false; nav.navigate("permissions") })
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { nav.navigate("create") },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Yeni hatırlatma") },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!vm.repo.geofencePermissionsOk()) item {
                Card(
                    Modifier.fillMaxWidth().clickable { nav.navigate("permissions") },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, null)
                        Text("Arka plan konum izni yok, hatırlatmalar tetiklenmez. Dokun ve izin ver.",
                            Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            item {
                Card(
                    Modifier.fillMaxWidth().clickable { nav.navigate("map") },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Map, null)
                        Column(Modifier.padding(start = 10.dp)) {
                            Text("Harita ve market alarmı", fontWeight = FontWeight.SemiBold)
                            Text(if (trackingOn) "Açık: bir marketin önünden geçince alarm çalacak"
                                else "Yakındaki marketleri gör, önünden geçince alarm çalsın",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            item {
                Card(
                    Modifier.fillMaxWidth().clickable { nav.navigate("sim") },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SportsEsports, null)
                        Column(Modifier.padding(start = 10.dp)) {
                            Text("Simülasyon (GPS'siz sunum)", fontWeight = FontWeight.SemiBold)
                            Text("Haritadaki kişiyi yön tuşlarıyla yürüt, hatırlatmalar gerçekteki gibi çalışsın",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // ---- EVREN akıllı öneriler
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.secondary)
                    Text("EVREN önerileri", Modifier.padding(start = 8.dp).weight(1f), fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { vm.loadSuggestions() }) { Text("Alışkanlıklarıma bak") }
                }
                sugStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            items(suggestions, key = { "s-${it.gorev}-${it.gun}" }) { s ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(14.dp)) {
                        Text(s.metin)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { vm.dismiss(s) }) { Text("Hayır") }
                            TextButton(onClick = {
                                vm.dismiss(s)
                                nav.navigate("create?prefill=" + Uri.encode(Gson().toJson(s.asParsed())))
                            }) { Text("Evet, oluştur") }
                        }
                    }
                }
            }

            // ---- Hatırlatmalar
            item { Text("Hatırlatmalar", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
            if (reminders.isEmpty()) item {
                Text("Henüz hatırlatma yok. \"Markete uğrayınca süt al\" gibi bir cümle yazarak başla.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            items(reminders, key = { it.reminder.id }) { r ->
                ReminderCard(r,
                    onOpen = { r.targets.firstOrNull()?.let { nav.navigate("compass/${it.id}") } },
                    onToggle = { vm.setActive(r.reminder.id, it) },
                    onDelete = { vm.delete(r.reminder.id) })
            }

            if (logs.isNotEmpty()) {
                item { Text("Son tetiklenmeler", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp)) }
                val fmt = SimpleDateFormat("d MMM HH:mm", Locale.forLanguageTag("tr"))
                items(logs.take(6), key = { "l-${it.id}" }) { l ->
                    Text("${fmt.format(Date(l.timestamp))} • ${l.placeName} • ${l.task}",
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ReminderCard(r: ReminderWithTargets, onOpen: () -> Unit, onToggle: (Boolean) -> Unit, onDelete: () -> Unit) {
    val rem = r.reminder
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(rem.task, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    color = if (rem.active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                Switch(checked = rem.active, onCheckedChange = onToggle)
            }
            val where = when {
                r.targets.size == 1 -> r.targets[0].name
                r.targets.size > 1 -> "${r.targets.size} ${rem.placeType ?: "yer"} noktası"
                else -> rem.placeName ?: "?"
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AssistChip(onClick = onOpen, label = { Text(where, maxLines = 1) },
                    leadingIcon = { Icon(if (rem.trigger == Reminder.TRIGGER_EXIT) Icons.AutoMirrored.Filled.Logout else Icons.Default.Place, null) })
                AssistChip(onClick = {}, label = { Text(Days.display(rem.day) + if (rem.recurring) " ↻" else "") })
                if (rem.createdByAi) AssistChip(onClick = {}, label = { Text("EVREN") })
                IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Sil") }
            }
        }
    }
}
