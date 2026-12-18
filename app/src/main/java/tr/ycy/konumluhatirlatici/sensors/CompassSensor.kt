package tr.ycy.konumluhatirlatici.sensors

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class Heading(val azimuthDeg: Float, val accuracy: Int)

/**
 * Manyetometre + ivmeölçer ile pusula yönü (manyetik kuzeye göre, derece).
 * Gerçek kuzeye çevirmek için GeomagneticField sapması ekranda eklenir.
 */
object CompassSensor {
    fun headings(sm: SensorManager): Flow<Heading> = callbackFlow {
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        if (accel == null || mag == null) { close(); return@callbackFlow }

        val g = FloatArray(3)
        val m = FloatArray(3)
        var hasG = false
        var hasM = false
        var magAccuracy = SensorManager.SENSOR_STATUS_UNRELIABLE
        val rot = FloatArray(9)
        val orient = FloatArray(3)
        var smoothed = Float.NaN
        val alpha = 0.15f

        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val target = if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) g else m
                // Alçak geçiren filtre: titreyen oku yumuşatır
                for (i in 0..2) target[i] = target[i] + alpha * (e.values[i] - target[i])
                if (e.sensor.type == Sensor.TYPE_ACCELEROMETER) hasG = true else hasM = true
                if (!hasG || !hasM) return
                if (!SensorManager.getRotationMatrix(rot, null, g, m)) return
                SensorManager.getOrientation(rot, orient)
                val az = ((Math.toDegrees(orient[0].toDouble()) + 360) % 360).toFloat()
                smoothed = if (smoothed.isNaN()) az else smoothAngle(smoothed, az, 0.2f)
                trySend(Heading(smoothed, magAccuracy))
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {
                if (s?.type == Sensor.TYPE_MAGNETIC_FIELD) magAccuracy = a
            }
        }
        sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        sm.registerListener(listener, mag, SensorManager.SENSOR_DELAY_UI)
        awaitClose { sm.unregisterListener(listener) }
    }

    /** 359° -> 1° geçişinde okun ters dönmemesi için açısal yumuşatma. */
    private fun smoothAngle(prev: Float, next: Float, k: Float): Float {
        var d = next - prev
        if (d > 180) d -= 360
        if (d < -180) d += 360
        return (prev + k * d + 360) % 360
    }
}
