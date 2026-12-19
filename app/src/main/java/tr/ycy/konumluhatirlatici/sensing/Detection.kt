package tr.ycy.konumluhatirlatici.sensing

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.withLock
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Place
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.data.TriggerLog
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.notify.AlertEvent
import tr.ycy.konumluhatirlatici.notify.AlertEvents
import tr.ycy.konumluhatirlatici.notify.AlertProcessor
import tr.ycy.konumluhatirlatici.notify.NotificationHelper
import tr.ycy.konumluhatirlatici.notify.ReminderAlertService
import tr.ycy.konumluhatirlatici.sensors.AlertMode
import java.io.File
import java.util.Calendar

/** Yer algılama yöntemleri. Karşılaştırmada GPS ve GPS-geofence aynı aile ("gps") sayılır. */
enum class Method(val label: String, val family: String, val familyLabel: String) {
    GPS("GPS (takip)", "gps", "GPS"),
    GPS_GEOFENCE("GPS (geofence)", "gps", "GPS"),
    WIFI("Wi-Fi", "wifi", "Wi-Fi"),
    CELL("Baz istasyonu", "baz", "Baz istasyonu"),
}

const val ENTER = "giris"
const val EXIT = "cikis"

data class DetectionEvent(
    val time: Long,
    val method: String,
    val methodLabel: String,
    val family: String,
    val placeId: Long,
    val place: String,
    val kind: String,
    val detail: String?,
    val alarm: Boolean,
)

data class MethodStat(val label: String, val count: Int, val firstCount: Int, val avgDelaySec: Double?)

/** Canlı durum: karşılaştırma ekranı bunları gösterir. */
object Sensing {
    val gpsLine = MutableStateFlow<String?>(null)
    val wifiLine = MutableStateFlow<String?>(null)
    val cellLine = MutableStateFlow<String?>(null)
    val cells = MutableStateFlow<List<CellObs>>(emptyList())
    val cellEstimate = MutableStateFlow<CellEstimate?>(null)
    /** "aile|placeId" -> içeride mi */
    val placeStates = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    /** "aile|placeId" -> son karar açıklaması (eşleşme yüzdesi vb.) */
    val placeDetails = MutableStateFlow<Map<String, String>>(emptyMap())
}

/** Algılama olaylarının kalıcı günlüğü (karşılaştırma için). */
object DetectionLog {
    private val gson = Gson()
    val events = MutableStateFlow<List<DetectionEvent>>(emptyList())
    private var loaded = false

    private fun file(context: Context) = File(context.filesDir, "algilama_gunlugu.json")

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        val type = object : TypeToken<List<DetectionEvent>>() {}.type
        events.value = runCatching { gson.fromJson<List<DetectionEvent>>(file(context).readText(), type) }
            .getOrNull() ?: emptyList()
        loaded = true
    }

    @Synchronized
    fun add(context: Context, e: DetectionEvent) {
        load(context)
        val list = (listOf(e) + events.value).take(300)
        events.value = list
        runCatching { file(context).writeText(gson.toJson(list)) }
    }

    @Synchronized
    fun clear(context: Context) {
        events.value = emptyList()
        runCatching { file(context).delete() }
    }

    /**
     * Aynı yere aynı yönde (giriş/çıkış) 15 dk içinde olan olaylar tek "gerçek olay" sayılır.
     * Her yöntem için: kaç kez algıladı, kaç kez ilk algılayan oldu, ilk algılayana göre ortalama gecikme.
     */
    fun stats(list: List<DetectionEvent>): List<MethodStat> {
        data class Group(val placeId: Long, val kind: String, val start: Long, val byFamily: MutableMap<String, Long>)
        val groups = mutableListOf<Group>()
        list.sortedBy { it.time }.forEach { e ->
            val g = groups.lastOrNull {
                it.placeId == e.placeId && it.kind == e.kind && e.time - it.start <= 15 * 60_000 && !it.byFamily.containsKey(e.family)
            }
            if (g != null) g.byFamily[e.family] = e.time
            else groups += Group(e.placeId, e.kind, e.time, mutableMapOf(e.family to e.time))
        }
        return Method.entries.distinctBy { it.family }.map { m ->
            val mine = groups.mapNotNull { g -> g.byFamily[m.family]?.let { g to it } }
            val firsts = mine.count { (g, t) -> t == g.byFamily.values.min() }
            val delays = mine.filter { (g, _) -> g.byFamily.size > 1 }.map { (g, t) -> (t - g.byFamily.values.min()) / 1000.0 }
            MethodStat(m.familyLabel, mine.size, firsts, delays.takeIf { it.isNotEmpty() }?.average())
        }
    }
}

/** Bir yöntemin bir yere giriş/çıkış kararı verdiği an çağrılır. */
object DetectionHub {
    @Volatile private var lastChecklist = 0L

    suspend fun onEvent(context: Context, method: Method, place: Place, kind: String, detail: String?, fireReminders: Boolean = true) {
        val s = Settings(context)
        val now = System.currentTimeMillis()
        var alarm = false

        if (place.isHome && kind == EXIT && s.homeExitEnabled) {
            val choice = s.homeExitMethod
            val allowed = choice == "ilk" || choice == method.family
            val cooldown = if (s.demoMode) 30_000L else 10 * 60_000L
            if (allowed && now - lastChecklist > cooldown) {
                lastChecklist = now
                alarm = true
                NotificationHelper.showChecklist(context, s.checklist, AlertMode.NORMAL, method.familyLabel)
                AlertEvents.emit(AlertEvent.HomeExit(AlertMode.NORMAL))
                val cal = Calendar.getInstance()
                AppDatabase.get(context).logs().insert(TriggerLog(
                    reminderId = null, task = "Evden çıkış listesi (${method.familyLabel})", placeName = place.name,
                    placeType = "ev", weekday = Days.todayIndex(cal), hour = cal.get(Calendar.HOUR_OF_DAY), kind = EXIT,
                ))
            }
        }

        DetectionLog.add(context, DetectionEvent(
            now, method.name, method.label, method.family, place.id, place.name, kind, detail, alarm,
        ))
        Log.i("DetectionHub", "${method.label}: ${place.name} $kind ${if (alarm) "(ALARM)" else ""} $detail")

        // Bu yere bağlı hatırlatmalar (yakınındaki hedefler) da aynı hattan tetiklenir.
        // Bekleme süresi (cooldown) aynı hatırlatmanın GPS ile ikinci kez çalmasını engeller.
        if (fireReminders && method != Method.GPS_GEOFENCE) {
            val trigger = if (kind == EXIT) Reminder.TRIGGER_EXIT else Reminder.TRIGGER_ENTER
            val ids = AppDatabase.get(context).reminders().activeWithTargets()
                .filter { it.reminder.trigger == trigger }
                .flatMap { it.targets }
                .filter { LocationHelper.distanceM(it.lat, it.lng, place.lat, place.lng) <= place.radiusM + 100 }
                .map { "t:${it.id}" }
            if (ids.isNotEmpty()) {
                val transition = if (kind == EXIT) ReminderAlertService.TRANSITION_EXIT else ReminderAlertService.TRANSITION_ENTER
                AlertProcessor(context).process(ids, transition, method.label, useSensors = false)
            }
        }
    }
}

/**
 * Her yöntem × her yer için içeride/dışarıda durum makinesi.
 * Sinyaller dalgalandığı için çıkış kararı ardışık birkaç "dışarıda" oyu ister.
 */
class PlaceTracker private constructor(private val context: Context) {

    companion object {
        @Volatile private var instance: PlaceTracker? = null
        /** Servis, simülasyon ve gerçek GPS aynı durum makinesini paylaşır. */
        fun shared(context: Context): PlaceTracker = instance ?: synchronized(this) {
            instance ?: PlaceTracker(context.applicationContext).also { instance = it }
        }
    }

    private val inside = mutableMapOf<String, Boolean>()
    private val counter = mutableMapOf<String, Int>()

    private val lock = kotlinx.coroutines.sync.Mutex()

    suspend fun vote(method: Method, place: Place, vote: Boolean?, detail: String, needIn: Int = 1, needOut: Int = 2) =
        lock.withLock { voteLocked(method, place, vote, detail, needIn, needOut) }

    private suspend fun voteLocked(method: Method, place: Place, vote: Boolean?, detail: String, needIn: Int, needOut: Int) {
        val key = "${method.family}|${place.id}"
        Sensing.placeDetails.value = Sensing.placeDetails.value + (key to detail)
        if (vote == null) return
        val prev = inside[key]
        if (prev == null) {
            inside[key] = vote
            publish()
            return
        }
        if (vote == prev) { counter.remove(key); return }
        val c = (counter[key] ?: 0) + 1
        counter[key] = c
        if (c >= (if (vote) needIn else needOut)) {
            inside[key] = vote
            counter.remove(key)
            publish()
            DetectionHub.onEvent(context, method, place, if (vote) ENTER else EXIT, detail)
        }
    }

    fun forget(placeIds: Set<Long>) {
        inside.keys.filter { k -> val id = k.substringAfter('|').toLongOrNull(); id == null || id !in placeIds }
            .forEach { inside.remove(it) }
        publish()
    }

    private fun publish() { Sensing.placeStates.value = inside.toMap() }
}
