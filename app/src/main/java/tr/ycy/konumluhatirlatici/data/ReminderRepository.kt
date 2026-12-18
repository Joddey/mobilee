package tr.ycy.konumluhatirlatici.data

import android.content.Context
import tr.ycy.konumluhatirlatici.evren.ValidReminder
import tr.ycy.konumluhatirlatici.location.GeofenceManager
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.location.PlaceFinder
import java.util.Locale

/** Hedef nokta adayı (kayıtlı yer, OSM sonucu ya da anlık konum). */
data class TargetSpec(
    val name: String,
    val lat: Double,
    val lng: Double,
    val radiusM: Float = 120f,
    val source: String,
    val distanceM: Float? = null,
)

data class Resolution(
    val candidates: List<TargetSpec>,
    /** Kullanıcıya gösterilecek açıklama ("Kayıtlı yerin 'Ev' ile eşleşti" gibi). */
    val note: String,
)

class ReminderRepository(private val context: Context) {

    private val db = AppDatabase.get(context)
    private val geofences = GeofenceManager(context)
    private val tr = Locale.forLanguageTag("tr")

    val reminders = db.reminders().observeAll()
    val places = db.places().observeAll()
    val logs = db.logs().observeRecent()

    /**
     * EVREN'in çıkardığı yer bilgisini gerçek koordinata çevirir.
     * Sıra: kayıtlı yer adı > kayıtlı yer türü > yakındaki uygun noktalar (OpenStreetMap).
     */
    suspend fun resolve(v: ValidReminder, here: Pair<Double, Double>?): Resolution {
        val saved = db.places().all()
        fun Place.spec() = TargetSpec(name, lat, lng, radiusM, "kayitli",
            here?.let { LocationHelper.distanceM(it.first, it.second, lat, lng) })

        v.placeName?.lowercase(tr)?.let { wanted ->
            val byName = saved.filter { it.name.lowercase(tr) == wanted }
                .ifEmpty { saved.filter { it.name.lowercase(tr).contains(wanted) || wanted.contains(it.name.lowercase(tr)) } }
            if (byName.isNotEmpty()) return Resolution(byName.map { it.spec() }, "Kayıtlı yerinle eşleşti: ${byName.joinToString { it.name }}")
        }
        val type = v.placeType
        if (type != null && type != "diğer") {
            val byType = saved.filter { it.type.lowercase(tr) == type || (type == "ev" && it.isHome) }
            if (byType.isNotEmpty()) return Resolution(byType.map { it.spec() }, "Kayıtlı \"$type\" yerlerin kullanılacak")
            if (PlaceFinder.supports(type) && here != null) {
                val found = runCatching { PlaceFinder.nearby(type, here.first, here.second) }
                found.exceptionOrNull()?.let {
                    return Resolution(emptyList(), "Yakındaki yerler aranamadı (${it.message}). Kayıtlı bir yer veya anlık konum seç.")
                }
                val list = found.getOrThrow().map { TargetSpec(it.name, it.lat, it.lng, 80f, "osm", it.distanceM) }
                return if (list.isEmpty()) Resolution(emptyList(), "Yakında \"$type\" bulunamadı. Kayıtlı bir yer seç.")
                else Resolution(list, "Yakındaki ${list.size} \"$type\" noktası bulundu (OpenStreetMap). Hangisine uğrarsan hatırlatılır.")
            }
        }
        return Resolution(emptyList(), "Bu yer için eşleşme yok. Kayıtlı bir yer ya da anlık konumunu seç.")
    }

    /** @return (hatırlatma id, geofence kuruldu mu) */
    suspend fun create(v: ValidReminder, sourceText: String, targets: List<TargetSpec>, byAi: Boolean): Pair<Long, Boolean> {
        val id = db.reminders().insert(Reminder(
            sourceText = sourceText, task = v.task, placeType = v.placeType,
            placeName = v.placeName ?: targets.singleOrNull()?.name,
            day = v.day, trigger = v.trigger, recurring = v.recurring, createdByAi = byAi,
        ))
        db.reminders().insertTargets(targets.take(GeofenceManager.MAX_TARGETS_PER_REMINDER).map {
            ReminderTarget(reminderId = id, name = it.name, lat = it.lat, lng = it.lng, radiusM = it.radiusM)
        })
        val ok = db.reminders().withTargets(id)?.let { geofences.registerReminder(it) } ?: false
        return id to ok
    }

    suspend fun setActive(id: Long, active: Boolean) {
        val r = db.reminders().withTargets(id) ?: return
        db.reminders().setActive(id, active)
        if (active) geofences.registerReminder(r.copy(reminder = r.reminder.copy(active = true)))
        else geofences.unregisterReminder(r)
    }

    suspend fun delete(id: Long) {
        db.reminders().withTargets(id)?.let { geofences.unregisterReminder(it) }
        db.reminders().delete(id)
    }

    suspend fun addPlace(name: String, type: String, lat: Double, lng: Double, radius: Float, home: Boolean): Long {
        if (home) db.places().clearHome()
        val id = db.places().insert(Place(name = name.trim(), type = type, lat = lat, lng = lng, radiusM = radius, isHome = home))
        if (home) geofences.registerHome()
        return id
    }

    suspend fun setHome(p: Place) {
        db.places().clearHome()
        db.places().update(p.copy(isHome = true))
        geofences.registerHome()
    }

    suspend fun deletePlace(p: Place) {
        db.places().delete(p)
        if (p.isHome) geofences.registerHome()
    }

    suspend fun target(id: Long) = db.reminders().target(id)
    suspend fun home() = db.places().home()
    suspend fun savedPlaceNames() = db.places().all().map { it.name }
    suspend fun allTargets() = db.reminders().activeWithTargets().flatMap { r -> r.targets.map { r.reminder to it } }
    suspend fun reRegisterAll() = geofences.reRegisterAll()
    fun geofencePermissionsOk() = geofences.hasPermissions()
}
