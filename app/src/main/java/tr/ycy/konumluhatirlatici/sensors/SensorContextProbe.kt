package tr.ycy.konumluhatirlatici.sensors

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

enum class Motion { DURUYOR, YURUYOR, ARACTA, BILINMIYOR }

/** Bildirimin nasıl verileceği. */
enum class AlertMode(val label: String) {
    NORMAL("Normal: kısa ses + kısa titreşim"),
    CEPTE("Cepte/çantada: ses + güçlü titreşim"),
    YUKSEK("Gürültülü ortam: yüksek ses + uzun titreşim"),
    ARACTA_ERTELE("Araçta: birkaç dakika sonra hatırlat"),
}

data class SensorReading(
    val proximityNear: Boolean?,
    val lux: Float?,
    val noiseDb: Float?,
    val steps: Int,
    val accelStd: Float?,
    val accelJitter: Float?,
    val motion: Motion,
) {
    val inPocket: Boolean
        get() = proximityNear == true && (lux == null || lux < POCKET_LUX)

    fun decide(): AlertMode = when {
        motion == Motion.ARACTA -> AlertMode.ARACTA_ERTELE
        noiseDb != null && noiseDb >= NOISY_DB -> AlertMode.YUKSEK
        inPocket -> AlertMode.CEPTE
        else -> AlertMode.NORMAL
    }

    fun summary(): String = buildString {
        append("Hareket: ${motion.name.lowercase()}")
        append(" • Cep: ${if (inPocket) "evet" else "hayır"}")
        lux?.let { append(" • Işık: ${it.toInt()} lx") }
        noiseDb?.let { append(" • Gürültü: ~${it.toInt()} dB") }
        if (steps > 0) append(" • Adım: $steps")
    }

    companion object {
        const val POCKET_LUX = 15f
        const val NOISY_DB = 70f
    }
}

/**
 * Bildirim anında ~2,5 sn boyunca sensörleri okuyup ortamı tahmin eder.
 * Mikrofondan yalnızca anlık ses şiddeti (RMS -> dB) hesaplanır; ses kaydı tutulmaz.
 */
class SensorContextProbe(private val context: Context) {

    private val sm = context.getSystemService(SensorManager::class.java)

    suspend fun probe(windowMs: Long = 2500, allowMic: Boolean = true): SensorReading = coroutineScope {
        val noise = async(Dispatchers.IO) { if (allowMic) measureNoiseDb(1200) else null }
        val r = collectSensors(windowMs)
        r.copy(noiseDb = noise.await())
    }

    private suspend fun collectSensors(windowMs: Long): SensorReading {
        val prox = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val stepDet = if (hasPerm(Manifest.permission.ACTIVITY_RECOGNITION))
            sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) else null

        var near: Boolean? = null
        var lux: Float? = null
        var steps = 0
        val mags = ArrayList<Float>(256)

        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_PROXIMITY -> near = e.values[0] < e.sensor.maximumRange.coerceAtMost(5f)
                    Sensor.TYPE_LIGHT -> lux = e.values[0]
                    Sensor.TYPE_STEP_DETECTOR -> steps++
                    Sensor.TYPE_ACCELEROMETER -> {
                        val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
                        mags.add(sqrt(x * x + y * y + z * z))
                    }
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        listOfNotNull(prox, light, stepDet).forEach { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
        accel?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        delay(windowMs)
        sm.unregisterListener(listener)

        val (std, jitter) = stats(mags)
        return SensorReading(near, lux, null, steps, std, jitter, classifyMotion(steps, std, jitter))
    }

    @SuppressLint("MissingPermission")
    suspend fun measureNoiseDb(ms: Long): Float? = withContext(Dispatchers.IO) {
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) return@withContext null
        val rate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return@withContext null
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
        } catch (e: Exception) { return@withContext null }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return@withContext null }
        val buf = ShortArray(minBuf)
        var sumSq = 0.0
        var n = 0L
        try {
            rec.startRecording()
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) {
                val read = rec.read(buf, 0, buf.size)
                if (read <= 0) break
                // Örnekler yalnızca bu döngüde enerjiye çevrilir; hiçbir yere yazılmaz.
                for (i in 0 until read) { val v = buf[i].toDouble(); sumSq += v * v }
                n += read
            }
        } catch (e: Exception) {
            return@withContext null
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        if (n == 0L) return@withContext null
        val rms = sqrt(sumSq / n)
        if (rms < 1.0) return@withContext null // arka planda mikrofon sessize alınır -> bilinmiyor
        // dBFS + ~90 dB: telefona göre değişen kaba bir SPL kalibrasyonu
        (20 * log10(rms / 32768.0) + 90).toFloat().coerceIn(20f, 120f)
    }

    private fun hasPerm(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    companion object {
        /** İvme büyüklüğünün standart sapması ve ardışık örnek farklarının ortalaması. */
        fun stats(m: List<Float>): Pair<Float?, Float?> {
            if (m.size < 20) return null to null
            val mean = m.average().toFloat()
            val std = sqrt(m.map { (it - mean) * (it - mean) }.average()).toFloat()
            val jitter = m.zipWithNext { a, b -> abs(b - a) }.average().toFloat()
            return std to jitter
        }

        /**
         * Basit sezgisel sınıflandırma:
         *  - Adım algılandıysa yürüyor.
         *  - Adım yok ama sürekli, yüksek frekanslı küçük titreşim varsa (motor/yol) araçta.
         *  - Neredeyse hiç değişim yoksa duruyor.
         */
        fun classifyMotion(steps: Int, std: Float?, jitter: Float?): Motion = when {
            std == null || jitter == null -> if (steps >= 2) Motion.YURUYOR else Motion.BILINMIYOR
            steps >= 2 || std > 1.8f -> Motion.YURUYOR
            std in 0.10f..1.8f && jitter > 0.06f -> Motion.ARACTA
            else -> Motion.DURUYOR
        }
    }
}
