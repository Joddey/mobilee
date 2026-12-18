package tr.ycy.konumluhatirlatici.tracking

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.data.TriggerLog
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.location.PlaceFinder
import tr.ycy.konumluhatirlatici.notify.AlertEvent
import tr.ycy.konumluhatirlatici.notify.AlertEvents
import tr.ycy.konumluhatirlatici.notify.NotificationHelper
import tr.ycy.konumluhatirlatici.sensors.AlertMode
import java.util.Calendar

/** Haritadan çekilen bir nokta (market, eczane, fırın ...). */
data class Poi(val name: String, val type: String, val lat: Double, val lng: Double) {
    val key: String get() = "$type|${"%.5f".format(lat)}|${"%.5f".format(lng)}"
}

/** Harita ekranı ile takip servisinin ortak durumu. */
object PoiStore {
    val pois = MutableStateFlow<List<Poi>>(emptyList())
    val running = MutableStateFlow(false)
    val location = MutableStateFlow<Location?>(null)
    val status = MutableStateFlow<String?>(null)
    val lastAlarm = MutableStateFlow<String?>(null)
    val loading = MutableStateFlow(false)

    /** Seçili türlerdeki yerleri OpenStreetMap'ten (Overpass) çeker. */
    suspend fun refresh(context: Context, lat: Double, lng: Double, radiusM: Int = 1500) {
        val types = Settings(context).trackTypes
        if (types.isEmpty()) { status.value = "Hiç yer türü seçili değil."; return }
        loading.value = true
        status.value = "Yakındaki yerler aranıyor…"
        val found = mutableListOf<Poi>()
        var failed = 0
        for (t in types) {
            try {
                found += PlaceFinder.nearby(t, lat, lng, radiusM, limit = 60).map { Poi(it.name, t, it.lat, it.lng) }
            } catch (e: Exception) {
                failed++
                Log.w("PoiStore", "$t aranamadı: ${e.message}")
            }
        }
        loading.value = false
        status.value = when {
            found.isEmpty() && failed > 0 -> "Yer araması başarısız (internet?). Tekrar dene."
            found.isEmpty() -> "Bu çevrede seçili türde yer bulunamadı."
            else -> "${found.size} yer bulundu (${types.joinToString()})"
        }
        if (found.isNotEmpty()) pois.value = found.distinctBy { it.key }
    }
}

/**
 * MARKET ALARMI — sürekli konum takibi.
 * Geofence'e güvenmek yerine her konum güncellemesinde yakındaki tüm marketlere uzaklığı
 * kendisi ölçer; yarıçapın içine girilince alarm çalar. Hızlıca önünden geçmeyi de yakalar.
 */
class TrackingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var fused: FusedLocationProviderClient
    @Volatile private var refreshing = false
    private var lastFetch: Location? = null
    private val alerted = mutableMapOf<String, Long>()
    private var updatesOn = false

    private val callback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            r.lastLocation?.let { onLocation(it) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        fused = LocationServices.getFusedLocationProviderClient(this)
    }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, NotificationHelper.trackingNotification(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (e: Exception) {
            Log.e(TAG, "Takip başlatılamadı", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!updatesOn) {
            val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 4000)
                .setMinUpdateIntervalMillis(2000)
                .build()
            fused.requestLocationUpdates(req, callback, Looper.getMainLooper())
            updatesOn = true
        }
        PoiStore.running.value = true
        Settings(this).trackingEnabled = true
        return START_STICKY
    }

    private fun onLocation(loc: Location) {
        PoiStore.location.value = loc
        if (loc.accuracy > 150f) return

        // Yeni bölgeye gelindiyse yakındaki yerleri tazele (Overpass'ı yormamak için 1,2 km'de bir)
        val lf = lastFetch
        if (!refreshing && (lf == null || lf.distanceTo(loc) > 1200f || PoiStore.pois.value.isEmpty())) {
            refreshing = true
            lastFetch = loc
            scope.launch {
                runCatching { PoiStore.refresh(this@TrackingService, loc.latitude, loc.longitude) }
                refreshing = false
            }
        }

        val settings = Settings(this)
        val radius = settings.alarmRadiusM
        val cooldown = if (settings.demoMode) 30_000L else 30 * 60_000L
        val now = System.currentTimeMillis()
        val nearest = PoiStore.pois.value
            .map { it to LocationHelper.distanceM(loc.latitude, loc.longitude, it.lat, it.lng) }
            .filter { it.second <= radius && now - (alerted[it.first.key] ?: 0L) > cooldown }
            .minByOrNull { it.second } ?: return
        alerted[nearest.first.key] = now
        scope.launch { alarm(nearest.first, nearest.second) }
    }

    private suspend fun alarm(p: Poi, distance: Float) {
        val settings = Settings(this)
        val db = AppDatabase.get(this)
        val now = System.currentTimeMillis()
        val reminders = db.reminders().activeWithTargets().map { it.reminder }.filter {
            it.placeType == p.type && it.trigger == Reminder.TRIGGER_ENTER &&
                Days.matchesToday(it.day) && now - it.lastFiredAt > 60_000L
        }
        if (reminders.isEmpty() && settings.alarmOnlyWithReminder) return

        NotificationHelper.showPoiAlarm(this, p, reminders, distance)
        reminders.forEach { db.reminders().markFired(it.id, now) }

        val cal = Calendar.getInstance()
        val task = reminders.joinToString { it.task }.ifEmpty { "${p.type} yakınında" }
        db.logs().insert(TriggerLog(
            reminderId = reminders.firstOrNull()?.id, task = task, placeName = p.name, placeType = p.type,
            weekday = Days.todayIndex(cal), hour = cal.get(Calendar.HOUR_OF_DAY), kind = "yakinlik",
        ))
        PoiStore.lastAlarm.value = "${p.name} • ${distance.toInt()} m • $task"
        AlertEvents.emit(AlertEvent.Fired(task, p.name, AlertMode.YUKSEK, null, "harita-takip"))
    }

    override fun onDestroy() {
        if (updatesOn) fused.removeLocationUpdates(callback)
        updatesOn = false
        PoiStore.running.value = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TrackingService"
        const val NOTIF_ID = 9_003

        fun start(context: Context) {
            Settings(context).trackingEnabled = true
            ContextCompat.startForegroundService(context, Intent(context, TrackingService::class.java))
        }

        fun stop(context: Context) {
            Settings(context).trackingEnabled = false
            context.stopService(Intent(context, TrackingService::class.java))
            PoiStore.running.value = false
        }
    }
}
