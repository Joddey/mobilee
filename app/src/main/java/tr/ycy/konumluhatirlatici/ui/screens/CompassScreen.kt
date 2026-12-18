package tr.ycy.konumluhatirlatici.ui.screens

import android.Manifest
import android.hardware.GeomagneticField
import android.hardware.SensorManager
import android.location.Location
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.ReminderTarget
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.location.MockLocationController
import tr.ycy.konumluhatirlatici.notify.ActionReceiver
import tr.ycy.konumluhatirlatici.sensors.CompassSensor
import tr.ycy.konumluhatirlatici.sensors.Heading
import tr.ycy.konumluhatirlatici.ui.theme.AccentAmber

/**
 * Pusula ekranı: manyetometre + ivmeölçerden telefonun baktığı yön, GPS'ten hedefin yönü.
 * Ok = hedefin kerterizi − telefonun yönü (gerçek kuzeye göre, manyetik sapma düzeltilmiş).
 */
@Composable
fun CompassScreen(nav: NavController, targetId: Long) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sm = remember { ctx.getSystemService(SensorManager::class.java) }

    var target by remember { mutableStateOf<ReminderTarget?>(null) }
    var task by remember { mutableStateOf("") }
    LaunchedEffect(targetId) {
        val db = AppDatabase.get(ctx)
        target = db.reminders().target(targetId)
        task = target?.let { db.reminders().withTargets(it.reminderId)?.reminder?.task } ?: ""
    }

    val heading by produceState<Heading?>(null) { CompassSensor.headings(sm).collect { value = it } }
    val mockPos by MockLocationController.position.collectAsState()
    val realPos by produceState<Location?>(null) {
        if (ctx.has(Manifest.permission.ACCESS_FINE_LOCATION)) LocationHelper.updates(ctx).collect { value = it }
    }
    val here = mockPos ?: realPos

    Scaffold(topBar = { BackBar("Yön oku", nav) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val t = target
            if (t == null) { Text("Hedef bulunamadı."); return@Column }
            Text(task, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(t.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

            val targetLoc = remember(t) { Location("hedef").apply { latitude = t.lat; longitude = t.lng } }
            val distance = here?.distanceTo(targetLoc)
            val bearing = here?.bearingTo(targetLoc) // gerçek kuzeye göre, -180..180
            val declination = here?.let {
                GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), it.altitude.toFloat(), System.currentTimeMillis()).declination
            } ?: 0f
            val trueHeading = heading?.let { (it.azimuthDeg + declination + 360) % 360 }
            val rawArrow = if (bearing != null && trueHeading != null) ((bearing - trueHeading) + 360) % 360 else 0f
            val arrow by animateFloatAsState(shortestTarget(rawArrow), label = "ok")

            val primary = MaterialTheme.colorScheme.primary
            val ring = MaterialTheme.colorScheme.outlineVariant
            val arrived = distance != null && distance <= t.radiusM
            Canvas(Modifier.size(280.dp)) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = size.minDimension / 2
                drawCircle(ring, r - 6, c, style = Stroke(6f))
                drawCircle(if (arrived) AccentAmber.copy(alpha = 0.25f) else primary.copy(alpha = 0.08f), r - 10, c)
                rotate(arrow, c) {
                    val p = Path().apply {
                        moveTo(c.x, c.y - r * 0.78f)
                        lineTo(c.x + r * 0.26f, c.y + r * 0.30f)
                        lineTo(c.x, c.y + r * 0.12f)
                        lineTo(c.x - r * 0.26f, c.y + r * 0.30f)
                        close()
                    }
                    drawPath(p, if (arrived) AccentAmber else primary)
                }
            }

            Text(
                when {
                    here == null -> "Konum bekleniyor…"
                    arrived -> "Vardın! 🎯"
                    else -> LocationHelper.formatDistance(distance!!)
                },
                fontSize = 40.sp, fontWeight = FontWeight.Bold,
            )
            if (heading == null) Text("Bu cihazda manyetometre yok; yalnızca mesafe gösteriliyor.", style = MaterialTheme.typography.bodySmall)
            else if (heading!!.accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW)
                Text("Pusula kalibrasyonu düşük: telefonu havada 8 çizerek çevir.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            if (mockPos != null) Text("Demo modu: konum sanal olarak veriliyor", style = MaterialTheme.typography.labelSmall)

            Button(onClick = {
                scope.launch {
                    ActionReceiver.markDone(ctx, t.reminderId)
                    nav.popBackStack()
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Yaptım, tamam") }
        }
    }
}

/** animateFloatAsState 350° -> 10° geçişinde uzun yoldan dönmesin diye sürekli açı tutar. */
private var lastArrow = 0f
private fun shortestTarget(target: Float): Float {
    var d = (target - (lastArrow % 360 + 360) % 360)
    if (d > 180) d -= 360
    if (d < -180) d += 360
    lastArrow += d
    return lastArrow
}
