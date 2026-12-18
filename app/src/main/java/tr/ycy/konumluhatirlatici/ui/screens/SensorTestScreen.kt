package tr.ycy.konumluhatirlatici.ui.screens

import android.Manifest
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.sensors.CompassSensor
import tr.ycy.konumluhatirlatici.sensors.Heading
import tr.ycy.konumluhatirlatici.sensors.Motion
import tr.ycy.konumluhatirlatici.sensors.SensorContextProbe
import tr.ycy.konumluhatirlatici.sensors.SensorReading
import tr.ycy.konumluhatirlatici.sensors.ShakeDetector
import kotlin.math.sqrt

/** Haftalık plandaki "sensör test ekranı": tüm sensörlerin canlı değerleri ve karar mantığı. */
@Composable
fun SensorTestScreen(nav: NavController) {
    val ctx = LocalContext.current
    val sm = remember { ctx.getSystemService(SensorManager::class.java) }
    val scope = rememberCoroutineScope()

    var accel by remember { mutableStateOf(floatArrayOf(0f, 0f, 0f)) }
    var prox by remember { mutableStateOf<Float?>(null) }
    var proxMax by remember { mutableFloatStateOf(5f) }
    var lux by remember { mutableStateOf<Float?>(null) }
    var steps by remember { mutableIntStateOf(0) }
    var shakes by remember { mutableIntStateOf(0) }
    var motion by remember { mutableStateOf(Motion.BILINMIYOR) }
    var stdTxt by remember { mutableStateOf("-") }
    val window = remember { ArrayDeque<Pair<Long, Float>>() }
    val stepTimes = remember { ArrayDeque<Long>() }

    DisposableEffect(Unit) {
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> {
                        accel = e.values.copyOf()
                        val now = System.currentTimeMillis()
                        val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                        window.addLast(now to m)
                        while (window.isNotEmpty() && now - window.first().first > 2500) window.removeFirst()
                        while (stepTimes.isNotEmpty() && now - stepTimes.first() > 2500) stepTimes.removeFirst()
                        val (std, jit) = SensorContextProbe.stats(window.map { it.second })
                        motion = SensorContextProbe.classifyMotion(stepTimes.size, std, jit)
                        stdTxt = if (std != null && jit != null) "σ=%.2f  titreşim=%.3f".format(std, jit) else "-"
                    }
                    Sensor.TYPE_PROXIMITY -> { prox = e.values[0]; proxMax = e.sensor.maximumRange }
                    Sensor.TYPE_LIGHT -> lux = e.values[0]
                    Sensor.TYPE_STEP_DETECTOR -> { steps++; stepTimes.addLast(System.currentTimeMillis()) }
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_PROXIMITY, Sensor.TYPE_LIGHT, Sensor.TYPE_STEP_DETECTOR).forEach { t ->
            sm.getDefaultSensor(t)?.let { sm.registerListener(l, it, if (t == Sensor.TYPE_ACCELEROMETER) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_NORMAL) }
        }
        val shake = ShakeDetector(sm) { shakes++ }.also { it.start() }
        onDispose { sm.unregisterListener(l); shake.stop() }
    }
    val heading by produceState<Heading?>(null) { CompassSensor.headings(sm).collect { value = it } }

    var noise by remember { mutableStateOf<String>("-") }
    var probing by remember { mutableStateOf(false) }
    var probe by remember { mutableStateOf<SensorReading?>(null) }

    Scaffold(topBar = { BackBar("Sensör testi", nav) }) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ValueRow("İvmeölçer", "x=%.2f y=%.2f z=%.2f".format(accel[0], accel[1], accel[2]))
            ValueRow("Hareket (2,5 sn pencere)", "${motion.name.lowercase()}   $stdTxt")
            ValueRow("Adım dedektörü", if (ctx.has(Manifest.permission.ACTIVITY_RECOGNITION)) "$steps adım" else "izin yok")
            ValueRow("Sallama", "$shakes kez algılandı")
            ValueRow("Yakınlık", prox?.let { "%.1f cm (%s)".format(it, if (it < proxMax.coerceAtMost(5f)) "YAKIN" else "uzak") } ?: "sensör yok")
            ValueRow("Ortam ışığı", lux?.let { "${it.toInt()} lx" } ?: "sensör yok")
            val inPocket = prox != null && prox!! < proxMax.coerceAtMost(5f) && (lux == null || lux!! < SensorReading.POCKET_LUX)
            ValueRow("Cep/çanta tahmini", if (inPocket) "CEPTE" else "elde/masada")
            ValueRow("Pusula (manyetometre+ivme)", heading?.let { "%.0f°".format(it.azimuthDeg) } ?: "sensör yok")
            ValueRow("Mikrofon (yalnızca dB)", noise)
            OutlinedButton(onClick = {
                scope.launch {
                    noise = "ölçülüyor…"
                    noise = SensorContextProbe(ctx).measureNoiseDb(1500)?.let { "~${it.toInt()} dB" } ?: "izin yok / ölçülemedi"
                }
            }) { Text("Gürültüyü ölç (1,5 sn, kayıt yok)") }

            Button(onClick = {
                scope.launch { probing = true; probe = SensorContextProbe(ctx).probe(); probing = false }
            }, enabled = !probing, modifier = Modifier.fillMaxWidth()) {
                if (probing) CircularProgressIndicator(strokeWidth = 2.dp) else Text("Bildirim anındaki ortam taramasını çalıştır")
            }
            probe?.let {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Karar: ${it.decide().label}", fontWeight = FontWeight.SemiBold)
                        Text(it.summary(), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ValueRow(label: String, value: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(value, fontFamily = FontFamily.Monospace)
        }
    }
}
