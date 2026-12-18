package tr.ycy.konumluhatirlatici.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import kotlinx.coroutines.tasks.await
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.ReminderWithTargets
import tr.ycy.konumluhatirlatici.data.Settings

/**
 * Sistemin geofence servisini yönetir. GPS'i biz açık tutmayız; Play Services
 * bölge sınırına yaklaşıldığında konumu kendisi izler (düşük pil tüketimi).
 *
 * Geofence kimlikleri:
 *   "t:<targetId>"  -> bir hatırlatmanın hedef noktası
 *   "home"          -> evden çıkış kontrol listesi
 */
class GeofenceManager(private val context: Context) {

    private val client = LocationServices.getGeofencingClient(context)
    private val db = AppDatabase.get(context)

    private val pendingIntent: PendingIntent by lazy {
        val intent = Intent(context, GeofenceReceiver::class.java)
        // Geofence PendingIntent'i Android 12+ için MUTABLE olmalı (sistem olayı içine yazar).
        PendingIntent.getBroadcast(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
    }

    fun hasPermissions(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        val bg = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        return fine == PackageManager.PERMISSION_GRANTED && bg == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    suspend fun registerReminder(r: ReminderWithTargets): Boolean {
        if (!hasPermissions() || r.targets.isEmpty() || !r.reminder.active) return false
        val transition = if (r.reminder.trigger == Reminder.TRIGGER_EXIT)
            Geofence.GEOFENCE_TRANSITION_EXIT else Geofence.GEOFENCE_TRANSITION_ENTER
        val fences = r.targets.map { t ->
            Geofence.Builder()
                .setRequestId("t:${t.id}")
                .setCircularRegion(t.lat, t.lng, t.radiusM)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(transition)
                .setNotificationResponsiveness(responsivenessMs())
                .build()
        }
        return addFences(fences, initialEnter = false)
    }

    suspend fun unregisterReminder(r: ReminderWithTargets) {
        if (r.targets.isEmpty()) return
        runCatching { client.removeGeofences(r.targets.map { "t:${it.id}" }).await() }
    }

    @SuppressLint("MissingPermission")
    suspend fun registerHome(): Boolean {
        runCatching { client.removeGeofences(listOf(HOME_ID)).await() }
        val home = db.places().home() ?: return false
        if (!hasPermissions() || !Settings(context).homeExitEnabled) return false
        val fence = Geofence.Builder()
            .setRequestId(HOME_ID)
            .setCircularRegion(home.lat, home.lng, home.radiusM.coerceAtLeast(100f))
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
            .setNotificationResponsiveness(responsivenessMs())
            .build()
        return addFences(listOf(fence), initialEnter = false)
    }

    /** Açılışta, yeniden başlatmada ve demo modu değişince tüm bölgeleri baştan kurar. */
    suspend fun reRegisterAll() {
        if (!hasPermissions()) return
        runCatching { client.removeGeofences(pendingIntent).await() }
        db.reminders().activeWithTargets().forEach { registerReminder(it) }
        registerHome()
    }

    @SuppressLint("MissingPermission")
    private suspend fun addFences(fences: List<Geofence>, initialEnter: Boolean): Boolean {
        val request = GeofencingRequest.Builder()
            .setInitialTrigger(if (initialEnter) GeofencingRequest.INITIAL_TRIGGER_ENTER else 0)
            .addGeofences(fences)
            .build()
        return try {
            client.addGeofences(request, pendingIntent).await()
            Log.i(TAG, "${fences.size} geofence eklendi: ${fences.map { it.requestId }}")
            true
        } catch (e: Exception) {
            // 1000 = GEOFENCE_NOT_AVAILABLE: konum servisleri kapalı veya "Google konum doğruluğu" kapalı
            Log.e(TAG, "Geofence eklenemedi", e)
            false
        }
    }

    /** Demo modunda bildirim gecikmesini en aza indir; normalde sistem pil için biraz bekletebilir. */
    private fun responsivenessMs(): Int = if (Settings(context).demoMode) 0 else 60_000

    companion object {
        const val HOME_ID = "home"
        private const val TAG = "GeofenceManager"
        /** Hatırlatma başına en fazla hedef nokta (Android'in sınırı uygulama başına 100). */
        const val MAX_TARGETS_PER_REMINDER = 8
    }
}
