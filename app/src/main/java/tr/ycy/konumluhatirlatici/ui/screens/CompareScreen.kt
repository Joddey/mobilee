package tr.ycy.konumluhatirlatici.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.sensing.DetectionLog
import tr.ycy.konumluhatirlatici.sensing.EXIT
import tr.ycy.konumluhatirlatici.sensing.Method
import tr.ycy.konumluhatirlatici.sensing.Sensing
import tr.ycy.konumluhatirlatici.sensing.SignalStore
import tr.ycy.konumluhatirlatici.tracking.PoiStore
import tr.ycy.konumluhatirlatici.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** GPS / Wi-Fi / baz istasyonu yöntemlerinin canlı durumu ve hangisinin daha iyi algıladığı. */
@Composable
fun CompareScreen(nav: NavController, vm: MainViewModel = viewModel()) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { DetectionLog.load(ctx); SignalStore.load(ctx) }

    val serviceOn by PoiStore.serviceOn.collectAsState()
    val gps by Sensing.gpsLine.collectAsState()
    val wifi by Sensing.wifiLine.collectAsState()
    val cell by Sensing.cellLine.collectAsState()
    val estimate by Sensing.cellEstimate.collectAsState()
    val gpsLoc by PoiStore.location.collectAsState()
    val states by Sensing.placeStates.collectAsState()
    val details by Sensing.placeDetails.collectAsState()
    val events by DetectionLog.events.collectAsState()
    val signals by SignalStore.all.collectAsState()
    val places by vm.places.collectAsStateWithLifecycle()
    val stats = remember(events) { DetectionLog.stats(events) }
    val fmt = remember { SimpleDateFormat("d MMM HH:mm:ss", Locale.forLanguageTag("tr")) }

    Scaffold(topBar = { BackBar("Yöntem karşılaştırma", nav) }) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!serviceOn) item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("İzleme kapalı. Ayarlar'dan GPS, Wi-Fi ve baz istasyonunu aç.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { nav.navigate("settings") }) { Text("Ayarlara git") }
                    }
                }
            }

            // ---- canlı durum
            item { Text("Şu an", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
            item { Line("GPS", gps ?: "—") }
            item { Line("Wi-Fi", wifi ?: "—") }
            item { Line("Baz istasyonu", cell ?: "—") }
            estimate?.let { e ->
                item {
                    val err = gpsLoc?.let { LocationHelper.distanceM(it.latitude, it.longitude, e.lat, e.lng) }
                    Line("Baz ile konum tahmini (${e.source})",
                        "%.5f, %.5f  ±%d m".format(Locale.US, e.lat, e.lng, e.rangeM) +
                            (err?.let { "\nGPS'e göre hata: ${LocationHelper.formatDistance(it)}" } ?: ""))
                }
            }

            // ---- yerler × yöntemler
            item { Text("Yerlerde durum", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
            if (places.isEmpty()) item { Text("Kayıtlı yer yok.", style = MaterialTheme.typography.bodySmall) }
            items(places, key = { "p${it.id}" }) { p ->
                val sig = signals[p.id]
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text(p.name + if (p.isHome) " (ev)" else "", fontWeight = FontWeight.SemiBold)
                        Text(sig?.summary() ?: "Sinyaller öğrenilmedi (yalnızca GPS kullanılabilir)",
                            style = MaterialTheme.typography.labelSmall)
                        Method.entries.distinctBy { it.family }.forEach { m ->
                            val key = "${m.family}|${p.id}"
                            val st = when (states[key]) { true -> "İÇERİDE"; false -> "dışarıda"; null -> "?" }
                            Text("${m.familyLabel}: $st  ${details[key] ?: ""}",
                                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }

            // ---- istatistik
            item { Text("Hangisi daha iyi?", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Yöntem        Algılama  İlk  Ort. gecikme", fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium)
                        stats.forEach { st ->
                            Text(
                                st.label.padEnd(14) + st.count.toString().padStart(8) + st.firstCount.toString().padStart(5) +
                                    "  " + (st.avgDelaySec?.let { "+%.0f sn".format(Locale.US, it) } ?: "—"),
                                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Text("Aynı yere aynı yönde 15 dk içindeki olaylar tek gerçek olay sayılır. \"İlk\": o olayı ilk algılayan. " +
                            "Gecikme: ilk algılayandan ne kadar sonra algıladığı.", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // ---- günlük
            item {
                Row(Modifier.padding(top = 8.dp)) {
                    Text("Olay günlüğü", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { DetectionLog.clear(ctx) }) { Text("Temizle") }
                }
            }
            if (events.isEmpty()) item { Text("Henüz olay yok. Yöntemleri açıp evden çıkıp geri gel.", style = MaterialTheme.typography.bodySmall) }
            items(events.take(100), key = { "e${it.time}-${it.method}-${it.placeId}-${it.kind}" }) { e ->
                Text(
                    "${fmt.format(Date(e.time))}  ${e.methodLabel}: ${e.place} ${if (e.kind == EXIT) "ÇIKIŞ" else "GİRİŞ"}" +
                        (if (e.alarm) "  🔔" else "") + (e.detail?.let { "\n   $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                )
            }
            item { Button(onClick = { nav.navigate("settings") }, modifier = Modifier.padding(vertical = 16.dp)) { Text("Yöntem ayarları") } }
        }
    }
}

@Composable
private fun Line(title: String, value: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}
