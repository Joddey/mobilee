package tr.ycy.konumluhatirlatici.sensors

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

/**
 * İvmeölçerde ani sarsıntı algılar. 1 sn içinde 2 güçlü sarsıntı = "salla".
 * Yanlış tetiklemeyi önlemek için tek darbe yetmez.
 */
class ShakeDetector(
    private val sm: SensorManager,
    private val thresholdG: Float = 2.5f,
    private val onShake: () -> Unit,
) : SensorEventListener {

    private var firstPeak = 0L
    private var lastShake = 0L

    fun start() {
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        val gx = e.values[0] / SensorManager.GRAVITY_EARTH
        val gy = e.values[1] / SensorManager.GRAVITY_EARTH
        val gz = e.values[2] / SensorManager.GRAVITY_EARTH
        val g = sqrt(gx * gx + gy * gy + gz * gz)
        if (g < thresholdG) return
        val now = System.currentTimeMillis()
        if (now - lastShake < 1500) return
        if (firstPeak != 0L && now - firstPeak in 150..1000) {
            lastShake = now
            firstPeak = 0L
            onShake()
        } else if (firstPeak == 0L || now - firstPeak > 1000) {
            firstPeak = now
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
