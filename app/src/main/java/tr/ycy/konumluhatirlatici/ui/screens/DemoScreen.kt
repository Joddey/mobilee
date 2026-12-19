package tr.ycy.konumluhatirlatici.ui.screens

import android.Manifest
import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.location.GeofenceManager
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.location.MockLocationController
import tr.ycy.konumluhatirlatici.notify.AlertEvent
import tr.ycy.konumluhatirlatici.notify.AlertEvents
import tr.ycy.konumluhatirlatici.notify.ReminderAlertService
import tr.ycy.konumluhatirlatici.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * DEMO MODU — sınıfta hedef yere gidemediğimiz için konum sanal verilir.
 * Yalnızca GPS verisinin KAYNAĞI değişir; geofence, sensör kontrolü ve bildirim gerçek koddan geçer.
 */
@Composable
fun DemoScreen(nav: NavController, vm: MainViewModel = viewModel()) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { Settings(ctx) }
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    val places by vm.places.collectAsStateWithLifecycle()
    val active by MockLocationController.active.collectAsState()
    val pos by MockLocationController.position.collectAsState()

    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val selected = remember(tick) { MockLocationController.isSelectedAsMockApp(ctx) }
    var msg by remember { mutableStateOf<String?>(null) }

    val events = remember { mutableStateListOf<AlertEvent>() }
    LaunchedEffect(Unit) { AlertEvents.flow.collect { events.add(0, it); if (events.size > 15) events.removeAt(events.lastIndex) } }

    /** Hedefin içine "gir". İçerideysek önce dışarı çıkılır, yoksa sistem GİRİŞ olayı üretmez. */
    fun enter(lat: Double, lng: Double, radius: Float, walk: Boolean) = scope.launch {
        val p = MockLocationController.position.value
        if (p != null && LocationHelper.distanceM(p.latitude, p.longitude, lat, lng) < radius + 150) {
            val (oLat, oLng) = MockLocationController.offset(lat, lng, 700.0, 200.0)
            msg = "Önce bölgenin dışına çıkılıyor…"
            MockLocationController.jumpTo(oLat, oLng)
            delay(6000)
        }
        if (walk) {
            msg = "Hedefe yürünüyor…"
            val (sLat, sLng) = MockLocationController.offset(lat, lng, 350.0, 200.0)
            if (p == null || LocationHelper.distanceM(p.latitude, p.longitude, lat, lng) > 3000) MockLocationController.jumpTo(sLat, sLng)
            MockLocationController.walkTo(lat, lng, 15).join()
        } else MockLocationController.jumpTo(lat, lng)
        msg = "Hedefe varıldı. Geofence olayı bekleniyor (birkaç sn – 1 dk)."
    }

    Scaffold(topBar = { BackBar("Demo modu", nav) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Kurulum", fontWeight = FontWeight.SemiBold)
                    Text("1. Ayarlar > Telefon hakkında > Yapım numarasına 7 kez dokun.\n" +
                        "2. Geliştirici seçenekleri > Sahte konum uygulaması seç > Konumlu Hatırlatıcı.",
                        style = MaterialTheme.typography.bodySmall)
                    Text(if (selected) "✓ Sahte konum uygulaması olarak seçili" else "✗ Henüz seçili değil",
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    if (!selected) OutlinedButton(onClick = {
                        runCatching { ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                    }) { Text("Geliştirici seçeneklerini aç") }
                }
            }

            OutlinedButton(onClick = { nav.navigate("sim") }, modifier = Modifier.fillMaxWidth()) {
                Text("Geliştirici seçeneği olmadan: Simülasyon ekranını aç")
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Sanal konum", fontWeight = FontWeight.SemiBold)
                    Text(pos?.let { "%.5f, %.5f".format(it.latitude, it.longitude) } ?: "kapalı",
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = active, enabled = selected && ctx.has(Manifest.permission.ACCESS_FINE_LOCATION),
                    onCheckedChange = { on ->
                        scope.launch {
                            if (on) {
                                settings.demoMode = true
                                GeofenceManager(ctx).reRegisterAll() // anında tepki için yeniden kur
                                val start = vm.repo.home()?.let { it.lat to it.lng }
                                    ?: LocationHelper.current(ctx)?.let { it.latitude to it.longitude }
                                    ?: (39.7516 to 30.4822) // ESOGÜ Meşelik kampüsü civarı
                                MockLocationController.start(ctx, start.first, start.second)
                                    .onFailure { msg = "Başlatılamadı: ${it.message}" }
                                    .onSuccess { msg = "Demo modu açık. Konum artık buradan veriliyor." }
                            } else {
                                MockLocationController.stop(ctx)
                                settings.demoMode = false
                                GeofenceManager(ctx).reRegisterAll()
                                msg = "Demo modu kapandı, gerçek GPS kullanılıyor."
                            }
                        }
                    },
                )
            }
            msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

            HorizontalDivider()
            Text("Hatırlatma hedefleri", fontWeight = FontWeight.SemiBold)
            val targets = reminders.filter { it.reminder.active }.flatMap { r -> r.targets.map { r.reminder to it } }
            if (targets.isEmpty()) Text("Aktif hatırlatma yok.", style = MaterialTheme.typography.bodySmall)
            targets.forEach { (r, t) ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text("${t.name} — ${r.task}", fontWeight = FontWeight.Medium)
                        pos?.let {
                            Text(LocationHelper.formatDistance(LocationHelper.distanceM(it.latitude, it.longitude, t.lat, t.lng)) + " uzakta",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val exit = r.trigger == Reminder.TRIGGER_EXIT
                            TextButton(enabled = active, onClick = {
                                if (exit) scope.launch {
                                    MockLocationController.jumpTo(t.lat, t.lng); delay(6000)
                                    val (a, b) = MockLocationController.offset(t.lat, t.lng, 700.0, 0.0)
                                    MockLocationController.jumpTo(a, b); msg = "Bölgeden çıkıldı."
                                } else enter(t.lat, t.lng, t.radiusM, walk = false)
                            }) { Text(if (exit) "Gir-çık" else "Işınlan") }
                            if (!exit) TextButton(enabled = active, onClick = { enter(t.lat, t.lng, t.radiusM, walk = true) }) { Text("Yürüyerek git") }
                            TextButton(onClick = { nav.navigate("compass/${t.id}") }) { Text("Pusula") }
                            // Sunumda geofence servisi gecikirse: aynı işleme hattını elle tetikler.
                            TextButton(onClick = {
                                ReminderAlertService.start(ctx, listOf("t:${t.id}"),
                                    if (exit) ReminderAlertService.TRANSITION_EXIT else ReminderAlertService.TRANSITION_ENTER, "demo-yedek")
                            }) { Text("Yedek") }
                        }
                    }
                }
            }

            HorizontalDivider()
            Text("Evden çıkış senaryosu", fontWeight = FontWeight.SemiBold)
            val home = places.firstOrNull { it.isHome }
            if (home == null) Text("Önce Yerlerim ekranından evini kaydet.", style = MaterialTheme.typography.bodySmall)
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = active, onClick = {
                    scope.launch {
                        msg = "Evdesin…"
                        MockLocationController.jumpTo(home.lat, home.lng)
                        delay(6000)
                        msg = "Evden uzaklaşılıyor…"
                        val (a, b) = MockLocationController.offset(home.lat, home.lng, home.radiusM + 400.0, 90.0)
                        MockLocationController.walkTo(a, b, 10).join()
                        msg = "Ev bölgesinden çıkıldı. Kontrol listesi gelmeli."
                    }
                }) { Text("Evden çık") }
                TextButton(onClick = {
                    ReminderAlertService.start(ctx, listOf(GeofenceManager.HOME_ID), ReminderAlertService.TRANSITION_EXIT, "demo-yedek")
                }) { Text("Yedek") }
            }

            HorizontalDivider()
            Text("Canlı olay akışı", fontWeight = FontWeight.SemiBold)
            val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.forLanguageTag("tr")) }
            if (events.isEmpty()) Text("Henüz olay yok.", style = MaterialTheme.typography.bodySmall)
            events.forEach { e ->
                val line = when (e) {
                    is AlertEvent.Fired -> "🔔 ${e.place}: ${e.task}\n   kip: ${e.mode.label}" + (e.reading?.let { "\n   ${it.summary()}" } ?: "") + "\n   kaynak: ${e.source}"
                    is AlertEvent.Skipped -> "⏭ ${e.task}: ${e.reason}"
                    is AlertEvent.HomeExit -> "🚪 Evden çıkış listesi (${e.mode.label})"
                    is AlertEvent.Snoozed -> "😴 Ertelendi (${e.delayMs / 60000} dk)"
                }
                Text("${fmt.format(Date(e.time))}  $line", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}
