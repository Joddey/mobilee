package tr.ycy.konumluhatirlatici.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.tasks.await

object LocationHelper {

    /** Tek seferlik güncel konum. İzin kontrolü çağıran tarafta yapılır. */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context): Location? {
        val client = LocationServices.getFusedLocationProviderClient(context)
        val req = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
            .setMaxUpdateAgeMillis(15_000)
            .setDurationMillis(10_000)
            .build()
        return runCatching { client.getCurrentLocation(req, null).await() }.getOrNull()
            ?: runCatching { client.lastLocation.await() }.getOrNull()
    }

    /** Ekran açıkken canlı konum akışı (pusula ekranı için). */
    @SuppressLint("MissingPermission")
    fun updates(context: Context, intervalMs: Long = 2000): kotlinx.coroutines.flow.Flow<Location> =
        kotlinx.coroutines.flow.callbackFlow {
            val client = LocationServices.getFusedLocationProviderClient(context)
            val cb = object : com.google.android.gms.location.LocationCallback() {
                override fun onLocationResult(r: com.google.android.gms.location.LocationResult) {
                    r.lastLocation?.let { trySend(it) }
                }
            }
            val req = com.google.android.gms.location.LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs).build()
            client.requestLocationUpdates(req, cb, android.os.Looper.getMainLooper())
            awaitClose { client.removeLocationUpdates(cb) }
        }

    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
        val out = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, out)
        return out[0]
    }

    fun formatDistance(m: Float): String =
        if (m < 1000) "${m.toInt()} m" else String.format(java.util.Locale.forLanguageTag("tr"), "%.1f km", m / 1000f)
}
