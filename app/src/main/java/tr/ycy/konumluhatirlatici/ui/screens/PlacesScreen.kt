package tr.ycy.konumluhatirlatici.ui.screens

import android.Manifest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.location.GeofenceManager
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.location.MockLocationController
import tr.ycy.konumluhatirlatici.sensing.SignalLearner
import tr.ycy.konumluhatirlatici.sensing.SignalStore
import tr.ycy.konumluhatirlatici.ui.MainViewModel

@Composable
fun PlacesScreen(nav: NavController, vm: MainViewModel = viewModel()) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val places by vm.places.collectAsStateWithLifecycle()
    val settings = remember { Settings(ctx) }

    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("market") }
    var radius by remember { mutableFloatStateOf(120f) }
    var isHome by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val signals by SignalStore.all.collectAsState()
    var learning by remember { mutableStateOf<Long?>(null) }
    var learnMsg by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { SignalStore.load(ctx) }

    var homeExit by remember { mutableStateOf(settings.homeExitEnabled) }
    var checklist by remember { mutableStateOf(settings.checklist.joinToString(", ")) }

    Scaffold(topBar = { BackBar("Yerlerim", nav) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (places.isEmpty()) Text("Henüz kayıtlı yer yok. Önce evini kaydetmen önerilir.", style = MaterialTheme.typography.bodyMedium)
            Text("Wi-Fi ve baz istasyonu ile algılama için o yerdeyken \"Sinyalleri öğren\"e bas (~20 sn).",
                style = MaterialTheme.typography.bodySmall)
            places.forEach { p ->
                val sig = signals[p.id]
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (p.isHome) Icons.Default.Home else Icons.Default.Place, null, tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(p.name, fontWeight = FontWeight.SemiBold)
                                Text("${p.type} • ${p.radiusM.toInt()} m${if (p.isHome) " • EV" else ""}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (!p.isHome) TextButton(onClick = { vm.setHome(p) }) { Text("Ev yap") }
                            IconButton(onClick = {
                                SignalStore.remove(ctx, p.id)
                                vm.deletePlace(p)
                            }) { Icon(Icons.Default.Delete, "Sil") }
                        }
                        Text(sig?.summary() ?: "Sinyaller öğrenilmedi", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                enabled = learning == null,
                                onClick = {
                                    if (!ctx.has(Manifest.permission.ACCESS_FINE_LOCATION)) { status = "Konum izni gerekli."; return@OutlinedButton }
                                    learning = p.id
                                    scope.launch {
                                        val r = SignalLearner.learn(ctx, p) { msg -> learnMsg = msg }
                                        learnMsg = "✓ ${p.name}: ${r.summary()}"
                                        learning = null
                                    }
                                },
                            ) { Text(if (learning == p.id) "Dinleniyor…" else "Sinyalleri öğren") }
                            if (sig != null) TextButton(onClick = { SignalStore.remove(ctx, p.id) }) { Text("Unut") }
                        }
                        if (learning == p.id || (learnMsg?.contains(p.name) == true)) learnMsg?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            HorizontalDivider()
            Text("Bulunduğun yeri kaydet", fontWeight = FontWeight.SemiBold)
            OutlinedTextField(name, { name = it }, label = { Text("Ad (ör. Ev, Kampüs Migros)") }, modifier = Modifier.fillMaxWidth())
            Picker("Tür", PLACE_TYPES, type) { type = it; if (it == "ev") isHome = true }
            Text("Yarıçap: ${radius.toInt()} m", style = MaterialTheme.typography.bodySmall)
            Slider(radius, { radius = it }, valueRange = 60f..400f, steps = 33)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(isHome, { isHome = it }); Text("Bu benim evim (evden çıkış listesi için)")
            }
            Button(
                onClick = {
                    scope.launch {
                        status = "Konum alınıyor…"
                        val mock = MockLocationController.position.value
                        val loc = if (mock != null) mock.latitude to mock.longitude
                        else if (ctx.has(Manifest.permission.ACCESS_FINE_LOCATION))
                            LocationHelper.current(ctx)?.let { it.latitude to it.longitude } else null
                        if (loc == null) { status = "Konum alınamadı. Konum izni ve GPS açık mı?"; return@launch }
                        vm.addPlace(name.ifBlank { type.replaceFirstChar { it.uppercase() } }, type, loc.first, loc.second, radius, isHome)
                        status = "Kaydedildi: ${"%.5f".format(loc.first)}, ${"%.5f".format(loc.second)}"
                        name = ""; isHome = false
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Şu anki konumu kaydet") }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

            HorizontalDivider()
            Text("Evden çıkış kontrol listesi", fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Evden çıkarken hatırlat", Modifier.weight(1f))
                Switch(homeExit, {
                    homeExit = it
                    settings.homeExitEnabled = it
                    scope.launch { GeofenceManager(ctx).registerHome() }
                })
            }
            OutlinedTextField(
                checklist, { checklist = it },
                label = { Text("Maddeler (virgülle ayır)") }, modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = {
                settings.checklist = checklist.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                status = "Kontrol listesi kaydedildi."
            }) { Text("Listeyi kaydet") }
        }
    }
}
