package tr.ycy.konumluhatirlatici.tracking

import android.content.Context
import android.location.Location
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.data.TriggerLog
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.notify.AlertEvent
import tr.ycy.konumluhatirlatici.notify.AlertEvents
import tr.ycy.konumluhatirlatici.notify.NotificationHelper
import tr.ycy.konumluhatirlatici.notify.ReminderAlertService
import tr.ycy.konumluhatirlatici.sensing.Method
import tr.ycy.konumluhatirlatici.sensing.PlaceTracker
import tr.ycy.konumluhatirlatici.sensing.Sensing
import tr.ycy.konumluhatirlatici.sensors.AlertMode
import java.util.Calendar
import java.util.Locale

/** Simülasyon modu: konum GPS'ten değil, haritadaki kişiden gelir. */
object SimState {
    val active = MutableStateFlow(false)
    /** Simülasyon açılmadan önceki demo ayarı (kapanınca geri yüklenir). */
    var previousDemo = false
}

/**
 * KONUM HATTI — gerçek GPS ve simülasyon aynı koddan geçer:
 *  1. Kayıtlı yerlere giriş/çıkış (GPS ailesi) -> evden çıkış listesi, yer olayları
 *  2. Hatırlatma hedeflerine giriş/çıkış (yalnızca simülasyonda; gerçekte bunu sistem geofence'i yapar)
 *     -> ReminderAlertService: sensör kontrolü, ortama uygun bildirim, sallayarak erteleme
 *  3. Market alarmı: yakındaki marketlerden birinin yarıçapına girilince alarm
 */
object LocationPipeline {

    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val alerted = mutableMapOf<String, Long>()
    private val targetInside = mutableMapOf<Long, Boolean>()
    @Volatile private var refreshing = false
    private var lastFetch: Location? = null

    fun resetSimulation() {
        targetInside.clear()
        alerted.clear()
    }

    suspend fun onLocation(context: Context, loc: Location, simulated: Boolean) = lock.withLock {
        val app = context.applicationContext
        val s = Settings(app)
        val db = AppDatabase.get(app)
        PoiStore.location.value = loc
        Sensing.gpsLine.value = "%.5f, %.5f ±%d m%s".format(Locale.US, loc.latitude, loc.longitude,
            loc.accuracy.toInt(), if (simulated) " (simülasyon)" else "")
        if (loc.accuracy > 150f) return@withLock

        // ---- 1. Kayıtlı yerler (ev, iş ...)
        if ((s.monitorGps || simulated) && loc.accuracy <= 80f) {
            val tracker = PlaceTracker.shared(app)
            db.places().all().forEach { p ->
                val d = LocationHelper.distanceM(loc.latitude, loc.longitude, p.lat, p.lng)
                val vote = when {
                    d <= p.radiusM -> true
                    d > p.radiusM + 40 -> false
                    else -> null
                }
                tracker.vote(Method.GPS, p, vote, "${d.toInt()} m" + if (simulated) " (sim)" else " (±${loc.accuracy.toInt()})",
                    needIn = 1, needOut = if (simulated) 1 else 2)
            }
        }

        // ---- 2. Hatırlatma hedefleri (simülasyonda sistem geofence'inin yerini tutar)
        if (simulated) {
            db.reminders().activeWithTargets().forEach { r ->
                r.targets.forEach { t ->
                    val inside = LocationHelper.distanceM(loc.latitude, loc.longitude, t.lat, t.lng) <= t.radiusM
                    val prev = targetInside[t.id]
                    targetInside[t.id] = inside
                    if (prev != null && prev != inside) {
                        val transition = if (inside) ReminderAlertService.TRANSITION_ENTER else ReminderAlertService.TRANSITION_EXIT
                        val wanted = if (r.reminder.trigger == Reminder.TRIGGER_EXIT) ReminderAlertService.TRANSITION_EXIT
                        else ReminderAlertService.TRANSITION_ENTER
                        if (transition == wanted) ReminderAlertService.start(app, listOf("t:${t.id}"), transition, "simülasyon")
                    }
                }
            }
        }

        // ---- 3. Market alarmı
        if (!s.trackingEnabled) return@withLock
        val lf = lastFetch
        if (!refreshing && (lf == null || lf.distanceTo(loc) > 1200f || PoiStore.pois.value.isEmpty())) {
            refreshing = true
            lastFetch = loc
            scope.launch {
                runCatching { PoiStore.refresh(app, loc.latitude, loc.longitude) }
                refreshing = false
            }
        }
        val cooldown = if (s.demoMode) 30_000L else 30 * 60_000L
        val now = System.currentTimeMillis()
        val nearest = PoiStore.pois.value
            .map { it to LocationHelper.distanceM(loc.latitude, loc.longitude, it.lat, it.lng) }
            .filter { it.second <= s.alarmRadiusM && now - (alerted[it.first.key] ?: 0L) > cooldown }
            .minByOrNull { it.second } ?: return@withLock
        alerted[nearest.first.key] = now
        scope.launch { poiAlarm(app, nearest.first, nearest.second) }
    }

    private suspend fun poiAlarm(context: Context, p: Poi, distance: Float) {
        val settings = Settings(context)
        val db = AppDatabase.get(context)
        val now = System.currentTimeMillis()
        val reminders = db.reminders().activeWithTargets().map { it.reminder }.filter {
            it.placeType == p.type && it.trigger == Reminder.TRIGGER_ENTER &&
                Days.matchesToday(it.day) && now - it.lastFiredAt > 60_000L
        }
        if (reminders.isEmpty() && settings.alarmOnlyWithReminder) return

        NotificationHelper.showPoiAlarm(context, p, reminders, distance)
        reminders.forEach { db.reminders().markFired(it.id, now) }

        val cal = Calendar.getInstance()
        val task = reminders.joinToString { it.task }.ifEmpty { "${p.type} yakınında" }
        db.logs().insert(TriggerLog(
            reminderId = reminders.firstOrNull()?.id, task = task, placeName = p.name, placeType = p.type,
            weekday = Days.todayIndex(cal), hour = cal.get(Calendar.HOUR_OF_DAY), kind = "yakinlik",
        ))
        PoiStore.lastAlarm.value = "${p.name} • ${distance.toInt()} m • $task"
        AlertEvents.emit(AlertEvent.Fired(task, p.name, AlertMode.YUKSEK, null, "market alarmı"))
    }
}
