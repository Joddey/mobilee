package tr.ycy.konumluhatirlatici.ui.screens

import android.Manifest
import android.location.Location
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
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
import tr.ycy.konumluhatirlatici.data.ReminderRepository
import tr.ycy.konumluhatirlatici.sensing.Sensing
import tr.ycy.konumluhatirlatici.tracking.Poi
import tr.ycy.konumluhatirlatici.tracking.PoiStore
import tr.ycy.konumluhatirlatici.tracking.TrackingService
import java.io.File

private val MAP_TYPES = listOf("market", "eczane", "fırın", "kafe", "banka", "atm", "kırtasiye")

/**
 * Harita: OpenStreetMap üzerinde yakındaki marketleri (ve seçilen diğer türleri) gösterir.
 * "Önünden geçince alarm" açıkken TrackingService konumu sürekli izler ve
 * herhangi bir noktanın yarıçapına girilince alarm çalar.
 */
@Composable
fun MapScreen(nav: NavController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { Settings(ctx) }

    // osmdroid ayarı MapView oluşmadan önce yapılmalı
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
            controller.setZoom(16.0)
            controller.setCenter(GeoPoint(39.7516, 30.4822))
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { mapView.onResume() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { mapView.onPause() }

    val pois by PoiStore.pois.collectAsState()
    val running by PoiStore.running.collectAsState()
    val status by PoiStore.status.collectAsState()
    val lastAlarm by PoiStore.lastAlarm.collectAsState()
    val loading by PoiStore.loading.collectAsState()
    val mockPos by MockLocationController.position.collectAsState()
    val realPos by produceState<Location?>(null) {
        if (ctx.has(Manifest.permission.ACCESS_FINE_LOCATION)) LocationHelper.updates(ctx, 3000).collect { value = it }
    }
    val here = mockPos ?: realPos

    var types by remember { mutableStateOf(settings.trackTypes) }
    var radius by remember { mutableFloatStateOf(settings.alarmRadiusM) }
    var onlyWithReminder by remember { mutableStateOf(settings.alarmOnlyWithReminder) }
    var centered by remember { mutableStateOf(false) }

    var pressed by remember { mutableStateOf<GeoPoint?>(null) }
    val estimate by Sensing.cellEstimate.collectAsState()

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun refreshAt(lat: Double, lng: Double) = scope.launch { PoiStore.refresh(ctx, lat, lng) }

    // ---- "Ben" işareti + ilk açılışta haritayı konuma ortala ve yerleri getir
    val meMarker = remember {
        Marker(mapView).apply {
            icon = ContextCompat.getDrawable(ctx, R.drawable.ic_me)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            title = "Buradasın"
            setInfoWindow(null)
        }
    }
    LaunchedEffect(here?.latitude, here?.longitude) {
        val h = here ?: return@LaunchedEffect
        val gp = GeoPoint(h.latitude, h.longitude)
        meMarker.position = gp
        if (!mapView.overlays.contains(meMarker)) mapView.overlays.add(meMarker)
        if (!centered) {
            centered = true
            mapView.controller.setCenter(gp)
            if (PoiStore.pois.value.isEmpty()) refreshAt(h.latitude, h.longitude)
        }
        mapView.invalidate()
    }

    // ---- Uzun bas: demo modunda oraya yürü
    LaunchedEffect(Unit) {
        val events = MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean = false
            override fun longPressHelper(p: GeoPoint?): Boolean {
                if (p == null) return false
                pressed = p
                return true
            }
        })
        mapView.overlays.add(0, events)
    }

    // ---- Yer işaretleri ve alarm yarıçapı çemberleri
    val poiOverlays = remember { mutableListOf<Overlay>() }
    LaunchedEffect(pois, radius) {
        mapView.overlays.removeAll(poiOverlays)
        poiOverlays.clear()
        pois.forEach { p ->
            val gp = GeoPoint(p.lat, p.lng)
            poiOverlays += Polygon(mapView).apply {
                setPoints(Polygon.pointsAsCircle(gp, radius.toDouble()))
                fillPaint.color = 0x33F2A541
                outlinePaint.color = 0xAAF2A541.toInt()
                outlinePaint.strokeWidth = 2f
                setInfoWindow(null)
            }
            poiOverlays += Marker(mapView).apply {
                position = gp
                title = p.name
                snippet = p.type
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
        }
        // Çemberler/işaretler "ben" işaretinin altında kalsın
        val meIndex = mapView.overlays.indexOf(meMarker)
        if (meIndex >= 0) mapView.overlays.addAll(meIndex, poiOverlays) else mapView.overlays.addAll(poiOverlays)
        mapView.invalidate()
    }

    // ---- Baz istasyonundan konum tahmini (OpenCellID anahtarı girildiyse): mor çember
    val estimateOverlay = remember { Polygon(mapView).apply { setInfoWindow(null) } }
    LaunchedEffect(estimate) {
        val e = estimate
        mapView.overlays.remove(estimateOverlay)
        if (e != null) {
            estimateOverlay.setPoints(Polygon.pointsAsCircle(GeoPoint(e.lat, e.lng), e.rangeM.toDouble()))
            estimateOverlay.fillPaint.color = 0x226A1B9A
            estimateOverlay.outlinePaint.color = 0xCC6A1B9A.toInt()
            estimateOverlay.outlinePaint.strokeWidth = 3f
            mapView.overlays.add(1.coerceAtMost(mapView.overlays.size), estimateOverlay)
        }
        mapView.invalidate()
    }

    // ---- Uzun basılan nokta: yer olarak kaydet ya da (demo) oraya yürü
    pressed?.let { gp ->
        AddPlaceDialog(
            demo = mockPos != null,
            defaultType = types.firstOrNull() ?: "market",
            onDismiss = { pressed = null },
            onWalk = {
                MockLocationController.walkTo(gp.latitude, gp.longitude, 10)
                Toast.makeText(ctx, "Oraya yürünüyor…", Toast.LENGTH_SHORT).show()
                pressed = null
            },
            onSave = { name, type ->
                scope.launch {
                    ReminderRepository(ctx).addPlace(name, type, gp.latitude, gp.longitude, 80f, home = type == "ev")
                    PoiStore.addLocal(Poi(name, type, gp.latitude, gp.longitude, saved = true))
                    if (type !in types) {
                        types = types + type
                        settings.trackTypes = types
                    }
                    Toast.makeText(ctx, "$name kaydedildi", Toast.LENGTH_SHORT).show()
                }
                pressed = null
            },
        )
    }

    Scaffold(topBar = { BackBar("Harita", nav) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
                Column(
                    Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SmallFloatingActionButton(onClick = {
                        val c = mapView.mapCenter
                        refreshAt(c.latitude, c.longitude)
                    }) { Icon(Icons.Default.Refresh, "Bu bölgeyi tara") }
                    SmallFloatingActionButton(onClick = {
                        here?.let { mapView.controller.animateTo(GeoPoint(it.latitude, it.longitude)) }
                    }) { Icon(Icons.Default.MyLocation, "Beni ortala") }
                }
                if (loading) CircularProgressIndicator(Modifier.align(Alignment.TopCenter).padding(12.dp).size(28.dp))
            }

            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MAP_TYPES.forEach { t ->
                            FilterChip(
                                selected = t in types,
                                onClick = {
                                    types = if (t in types) types - t else types + t
                                    settings.trackTypes = types
                                    val c = here?.let { it.latitude to it.longitude }
                                        ?: mapView.mapCenter.let { it.latitude to it.longitude }
                                    refreshAt(c.first, c.second)
                                },
                                label = { Text(t) },
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Önünden geçince alarm çal", fontWeight = FontWeight.SemiBold)
                            Text(if (running) "Açık: konum sürekli izleniyor" else "Kapalı",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = running, onCheckedChange = { on ->
                            if (on) {
                                if (!ctx.has(Manifest.permission.ACCESS_FINE_LOCATION)) {
                                    Toast.makeText(ctx, "Önce konum izni ver.", Toast.LENGTH_SHORT).show()
                                    nav.navigate("permissions")
                                    return@Switch
                                }
                                if (Build.VERSION.SDK_INT >= 33 && !ctx.has(Manifest.permission.POST_NOTIFICATIONS))
                                    notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                                TrackingService.start(ctx)
                            } else TrackingService.stop(ctx)
                        })
                    }
                    Text("Alarm mesafesi: ${radius.toInt()} m", style = MaterialTheme.typography.bodySmall)
                    Slider(radius, { radius = it }, valueRange = 30f..150f,
                        onValueChangeFinished = { settings.alarmRadiusM = radius })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(onlyWithReminder, {
                            onlyWithReminder = it
                            settings.alarmOnlyWithReminder = it
                        })
                        Text("Sadece o türde hatırlatmam varsa çal", style = MaterialTheme.typography.bodySmall)
                    }
                    status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    lastAlarm?.let { Text("Son alarm: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    Text(if (mockPos != null) "Haritaya uzun bas: yer ekle ya da (demo) oraya yürü."
                        else "Haritaya uzun basarak listede olmayan bir marketi kendin ekleyebilirsin.",
                        style = MaterialTheme.typography.labelSmall)
                    estimate?.let { Text("Mor çember: baz istasyonundan konum tahmini (±${it.rangeM} m)", style = MaterialTheme.typography.labelSmall) }
                    if (here == null) OutlinedButton(onClick = { nav.navigate("permissions") }) { Text("Konum yok – izinleri kontrol et") }
                }
            }
        }
    }
}


@Composable
private fun AddPlaceDialog(
    demo: Boolean,
    defaultType: String,
    onDismiss: () -> Unit,
    onWalk: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(defaultType) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bu nokta") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Yer adı (ör. Kampüs Migros)") }, singleLine = true)
                Picker("Tür", PLACE_TYPES, type) { type = it }
                if (demo) OutlinedButton(onClick = onWalk) { Text("Demo: oraya yürü") }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.ifBlank { type.replaceFirstChar { it.uppercase() } }, type) }) { Text("Yer olarak kaydet") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } },
    )
}
