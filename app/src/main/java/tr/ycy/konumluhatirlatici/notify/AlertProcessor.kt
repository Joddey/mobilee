package tr.ycy.konumluhatirlatici.notify

import android.content.Context
import android.util.Log
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.data.TriggerLog
import tr.ycy.konumluhatirlatici.location.GeofenceManager
import tr.ycy.konumluhatirlatici.sensors.AlertMode
import tr.ycy.konumluhatirlatici.sensors.SensorContextProbe
import tr.ycy.konumluhatirlatici.sensors.SensorReading
import java.util.Calendar

/**
 * Bir geofence olayının işlenmesi. GPS'ten de demo modundan da gelse aynı kod çalışır.
 * @return gösterilen hatırlatmaların (reminderId, targetId) listesi (sallayarak erteleme için)
 */
class AlertProcessor(private val context: Context) {

    private val db = AppDatabase.get(context)
    private val settings = Settings(context)

    suspend fun process(ids: List<String>, transition: String, source: String, useSensors: Boolean): List<Pair<Long, Long>> {
        val shown = mutableListOf<Pair<Long, Long>>()
        var reading: SensorReading? = null
        suspend fun readingOnce(): SensorReading? {
            if (!useSensors) return null
            if (reading == null) reading = runCatching { SensorContextProbe(context).probe() }.getOrNull()
            return reading
        }
        val cal = Calendar.getInstance()

        // Aynı hatırlatmanın birden çok hedefi aynı anda tetiklenirse bir kez göster.
        val handledReminders = mutableSetOf<Long>()

        for (id in ids) {
            if (id == GeofenceManager.HOME_ID) {
                if (transition != ReminderAlertService.TRANSITION_EXIT || !settings.homeExitEnabled) continue
                val mode = readingOnce()?.decide()?.let { if (it == AlertMode.ARACTA_ERTELE) AlertMode.NORMAL else it }
                    ?: AlertMode.NORMAL
                NotificationHelper.showChecklist(context, settings.checklist, mode)
                db.logs().insert(TriggerLog(
                    reminderId = null, task = "Evden çıkış listesi", placeName = "Ev", placeType = "ev",
                    weekday = Days.todayIndex(cal), hour = cal.get(Calendar.HOUR_OF_DAY), kind = "cikis",
                ))
                AlertEvents.emit(AlertEvent.HomeExit(mode))
                continue
            }
            if (!id.startsWith("t:")) continue
            val target = db.reminders().target(id.removePrefix("t:").toLongOrNull() ?: continue) ?: continue
            if (!handledReminders.add(target.reminderId)) continue
            val rw = db.reminders().withTargets(target.reminderId) ?: continue
            val r = rw.reminder

            val expected = if (r.trigger == Reminder.TRIGGER_EXIT) ReminderAlertService.TRANSITION_EXIT else ReminderAlertService.TRANSITION_ENTER
            when {
                !r.active -> { skip(r, "pasif"); continue }
                transition != expected -> continue
                !Days.matchesToday(r.day) -> { skip(r, "bugün ${Days.todayName()}, hatırlatma ${r.day} için"); continue }
                System.currentTimeMillis() - r.lastFiredAt < cooldownMs() -> { skip(r, "az önce gösterildi"); continue }
            }

            val rd = readingOnce()
            val mode = rd?.decide() ?: AlertMode.NORMAL
            Log.i(TAG, "Hatırlatma ${r.id} -> $mode (${rd?.summary()})")
            db.reminders().markFired(r.id, System.currentTimeMillis())
            db.logs().insert(TriggerLog(
                reminderId = r.id, task = r.task, placeName = target.name, placeType = r.placeType,
                weekday = Days.todayIndex(cal), hour = cal.get(Calendar.HOUR_OF_DAY), kind = r.trigger,
            ))

            if (mode == AlertMode.ARACTA_ERTELE) {
                // Sürüş sırasında dikkat dağıtmamak için 3 dk sonra hatırlat.
                settings.lastAlertMode = AlertMode.CEPTE.name
                ActionReceiver.snooze(context, r.id, target.id, 3 * 60_000L, deferred = true)
                NotificationHelper.showInfo(context, 9_100 + (r.id % 50).toInt(), "Araçta olduğun algılandı",
                    "\"${r.task}\" 3 dakika sonra hatırlatılacak.")
            } else {
                settings.lastAlertMode = mode.name
                NotificationHelper.showReminder(context, r.id, target.id, target.name, r.task, mode, rd?.let { "${mode.label}\n${it.summary()}" })
                shown += r.id to target.id
            }
            AlertEvents.emit(AlertEvent.Fired(r.task, target.name, mode, rd, source))
        }
        return shown
    }

    private fun skip(r: Reminder, why: String) {
        Log.i(TAG, "Atlandı ${r.id}: $why")
        AlertEvents.emit(AlertEvent.Skipped(r.task, why))
    }

    /** Aynı hatırlatma kısa sürede tekrar çalmasın. Demo'da kısa tutulur. */
    private fun cooldownMs() = if (settings.demoMode) 20_000L else 20 * 60_000L

    companion object { private const val TAG = "AlertProcessor" }
}
