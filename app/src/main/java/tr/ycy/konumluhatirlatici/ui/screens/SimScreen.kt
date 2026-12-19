package tr.ycy.konumluhatirlatici.ui.screens

import android.Manifest
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import tr.ycy.konumluhatirlatici.R
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.location.MockLocationController
import tr.ycy.konumluhatirlatici.notify.AlertEvent
import tr.ycy.konumluhatirlatici.notify.AlertEvents
import tr.ycy.konumluhatirlatici.tracking.LocationPipeline
import tr.ycy.konumluhatirlatici.tracking.PoiStore
import tr.ycy.konumluhatirlatici.tracking.SimState
import tr.ycy.konumluhatirlatici.ui.MainViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos

/**
 * SİMÜLASYON — sınıfta GPS çekmediği için konum haritadaki kişiden gelir.
 * Kişi yön tuşlarıyla (ekrandaki tuşlar ya da klavyenin ok tuşları) yürütülür, haritaya dokununca ışınlanır.
 * Her adım gerçek GPS ile aynı konum hattından geçer: hatırlatma, sensör kontrolü, market alarmı,
 * evden çıkış listesi ve sallayarak erteleme gerçekteki gibi çalışır. Geliştirici seçeneği gerekmez.
 */
@Composable
fun SimScreen(nav: NavController, vm: MainViewModel = viewModel()) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { Settings(ctx) }

    val mapView = remember {
        Configuration.getInstance().apply {
            userAgentValue = ctx.packageName
            osmdroidBasePath = File(ctx.cacheDir, "osmdroid")
            osmdroidTileCache = File(ctx.cacheDir, "osmdroid/tiles")
        }
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(17.5)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { mapView.onResume() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { mapView.onPause() }

    val pos by MockLocationController.position.collectAsState()
    val pois by PoiStore.pois.collectAsState()
    val poiStatus by PoiStore.status.collectAsState()
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    val places by vm.places.collectAsStateWithLifecycle()

    var step by remember { mutableDoubleStateOf(10.0) }
    var marketAlarm by remember { mutableStateOf(settings.trackingEnabled) }
    val events = remember { mutableStateListOf<AlertEvent>() }
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.forLanguageTag("tr")) }
    val focus = remember { FocusRequester() }

    // ---- Simülasyonu başlat: başlangıç noktası ev > gerçek son konum > ESOGÜ
    LaunchedEffect(Unit) {
        if (!SimState.active.value) {
            SimState.previousDemo = settings.demoMode
            settings.demoMode = true // kısa bekleme süreleri: aynı hatırlatma 20-30 sn sonra tekrar denenebilir
            SimState.active.value = true
            LocationPipeline.resetSimulation()
        }
        if (MockLocationController.position.value == null) {
            val start = vm.repo.home()?.let { it.lat to it.lng }
                ?: (if (ctx.has(Manifest.permission.ACCESS_FINE_LOCATION))
                    LocationHelper.current(ctx)?.let { it.latitude to it.longitude } else null)
                ?: (39.7516 to 30.4822)
            MockLocationController.jumpTo(start.first, start.second)
        }
        MockLocationController.position.value?.let {
            mapView.controller.setCenter(GeoPoint(it.latitude, it.longitude))
            if (PoiStore.pois.value.isEmpty()) PoiStore.refresh(ctx, it.latitude, it.longitude)
        }
        runCatching { focus.requestFocus() }
    }
    // ---- Her konum değişimi gerçek konum hattına gider
    LaunchedEffect(Unit) {
        MockLocationController.position.filterNotNull().collect {
            runCatching { LocationPipeline.onLocation(ctx, it, simulated = true) }
        }
    }
    LaunchedEffect(Unit) {
        AlertEvents.flow.collect { events.add(0, it); if (events.size > 4) events.removeAt(events.lastIndex) }
    }

    fun moveTo(lat: Double, lng: Double, recenter: Boolean = true) {
        MockLocationController.jumpTo(lat, lng)
        if (recenter) mapView.controller.setCenter(GeoPoint(lat, lng))
    }

    /** Kuzeye dn, doğuya de metre yürü. */
    fun move(dn: Double, de: Double) {
        val p = MockLocationController.position.value ?: return
        val lat = p.latitude + dn / 111_320.0
        val lng = p.longitude + de / (111_320.0 * cos(Math.toRadians(p.latitude)))
        moveTo(lat, lng)
    }

    // ---- Kişi işareti
    val person = remember {
        Marker(mapView).apply {
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_person)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            title = "Sen (simülasyon)"
        }
    }
    LaunchedEffect(pos?.latitude, pos?.longitude) {
        val p = pos ?: return@LaunchedEffect
        person.position = GeoPoint(p.latitude, p.longitude)
        mapView.overlays.remove(person)
        mapView.overlays.add(person)
        mapView.invalidate()
    }

    // ---- Haritaya dokun: oraya ışınlan
    LaunchedEffect(Unit) {
        mapView.overlays.add(0, MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                if (p == null) return false
                moveTo(p.latitude, p.longitude, recenter = false)
                return true
            }
            override fun longPressHelper(p: GeoPoint?): Boolean = false
        }))
    }

    // ---- Kayıtlı yerler (yeşil), hatırlatma hedefleri (mavi), marketler (turuncu)
    val drawn = remember { mutableListOf<Overlay>() }
    LaunchedEffect(pois, reminders, places) {
        mapView.overlays.removeAll(drawn)
        drawn.clear()
        fun circle(lat: Double, lng: Double, r: Float, fill: Int, line: Int) = Polygon(mapView).apply {
            setPoints(Polygon.pointsAsCircle(GeoPoint(lat, lng), r.toDouble()))
            fillPaint.color = fill
            outlinePaint.color = line
            outlinePaint.strokeWidth = 3f
            setInfoWindow(null)
        }
        fun pin(lat: Double, lng: Double, t: String, sub: String) = Marker(mapView).apply {
            position = GeoPoint(lat, lng); title = t; snippet = sub
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        }
        pois.forEach {
            drawn += circle(it.lat, it.lng, settings.alarmRadiusM, 0x33F2A541, 0xAAF2A541.toInt())
            drawn += pin(it.lat, it.lng, it.name, it.type)
        }
        places.forEach {
            drawn += circle(it.lat, it.lng, it.radiusM, 0x2243A047, 0xCC43A047.toInt())
            drawn += pin(it.lat, it.lng, it.name + if (it.isHome) " (ev)" else "", "kayıtlı yer")
        }
        reminders.filter { it.reminder.active }.forEach { r ->
            r.targets.forEach { t ->
                drawn += circle(t.lat, t.lng, t.radiusM, 0x221E88E5, 0xCC1E88E5.toInt())
                drawn += pin(t.lat, t.lng, r.reminder.task, t.name)
            }
        }
        mapView.overlays.addAll(1.coerceAtMost(mapView.overlays.size), drawn)
        mapView.overlays.remove(person); mapView.overlays.add(person)
        mapView.invalidate()
    }

    // En yakın hatırlatma hedefi
    val nearest = pos?.let { p ->
        reminders.filter { it.reminder.active }.flatMap { r -> r.targets.map { r.reminder to it } }
            .map { (r, t) -> Triple(r, t, LocationHelper.distanceM(p.latitude, p.longitude, t.lat, t.lng)) }
            .minByOrNull { it.third }
    }

    Scaffold(topBar = { BackBar("Simülasyon", nav) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad)
                .focusRequester(focus).focusable()
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.DirectionUp, Key.W -> move(step, 0.0)
                        Key.DirectionDown, Key.S -> move(-step, 0.0)
                        Key.DirectionLeft, Key.A -> move(0.0, -step)
                        Key.DirectionRight, Key.D -> move(0.0, step)
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                },
        ) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

                // Son olaylar (bildirimlerle aynı anda ekranda görünür)
                if (events.isNotEmpty()) Surface(
                    Modifier.align(Alignment.TopCenter).padding(8.dp).fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    shape = MaterialTheme.shapes.medium, tonalElevation = 4.dp,
                ) {
                    Column(Modifier.padding(8.dp)) {
                        events.forEach { e ->
                            val line = when (e) {
                                is AlertEvent.Fired -> "🔔 ${e.place}: ${e.task} (${e.source})"
                                is AlertEvent.Skipped -> "⏭ ${e.task}: ${e.reason}"
                                is AlertEvent.HomeExit -> "🚪 Evden çıkış listesi"
                                is AlertEvent.Snoozed -> "😴 Ertelendi"
                            }
                            Text("${fmt.format(Date(e.time))} $line", style = MaterialTheme.typography.bodySmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }

                // Yön tuşları
                Column(
                    Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    HoldButton(Icons.Default.KeyboardArrowUp, "Kuzey") { move(step, 0.0) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        HoldButton(Icons.Default.KeyboardArrowLeft, "Batı") { move(0.0, -step) }
                        Surface(
                            onClick = { pos?.let { mapView.controller.animateTo(GeoPoint(it.latitude, it.longitude)) } },
                            modifier = Modifier.size(52.dp).padding(4.dp), shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.MyLocation, "Ortala") } }
                        HoldButton(Icons.Default.KeyboardArrowRight, "Doğu") { move(0.0, step) }
                    }
                    HoldButton(Icons.Default.KeyboardArrowDown, "Güney") { move(-step, 0.0) }
                }
            }

            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Adım:", style = MaterialTheme.typography.bodySmall)
                        listOf(5.0, 15.0, 40.0).forEach { v ->
                            FilterChip(step == v, { step = v }, { Text("${v.toInt()} m") })
                        }
                        Spacer(Modifier.weight(1f))
                        Text("Market alarmı", style = MaterialTheme.typography.bodySmall)
                        Switch(marketAlarm, {
                            marketAlarm = it
                            settings.trackingEnabled = it
                            PoiStore.running.value = it
                        })
                    }
                    Text(
                        nearest?.let { (r, t, d) -> "En yakın hedef: ${r.task} • ${t.name} • ${LocationHelper.formatDistance(d)}" +
                            if (d <= t.radiusM) " (içindesin)" else "" }
                            ?: "Aktif hatırlatma yok. Önce bir hatırlatma oluştur.",
                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("Yön tuşlarına bas ya da basılı tut, haritada bir yere dokunarak ışınlan. " +
                        "Mavi: hatırlatma hedefi • Yeşil: kayıtlı yer • Turuncu: market.",
                        style = MaterialTheme.typography.labelSmall)
                    poiStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = nearest != null, onClick = { nearest?.let { nav.navigate("compass/${it.second.id}") } }) {
                            Text("Pusula")
                        }
                        Button(onClick = {
                            SimState.active.value = false
                            settings.demoMode = SimState.previousDemo
                            MockLocationController.clearIfNotMocking()
                            LocationPipeline.resetSimulation()
                            nav.popBackStack()
                        }) { Text("Simülasyonu bitir") }
                    }
                }
            }
        }
    }
}

/** Basınca bir adım, basılı tutunca sürekli yürür. */
@Composable
private fun HoldButton(icon: ImageVector, desc: String, onStep: () -> Unit) {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(onStep)
    Surface(
        Modifier.size(56.dp).padding(4.dp).pointerInput(Unit) {
            detectTapGestures(onPress = {
                val job = scope.launch {
                    current()
                    delay(350)
                    while (isActive) { current(); delay(120) }
                }
                tryAwaitRelease()
                job.cancel()
            })
        },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shadowElevation = 4.dp,
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, desc, Modifier.size(32.dp)) }
    }
}
