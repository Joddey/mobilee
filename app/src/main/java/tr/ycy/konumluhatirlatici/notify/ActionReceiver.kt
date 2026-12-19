package tr.ycy.konumluhatirlatici.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.location.GeofenceManager
import tr.ycy.konumluhatirlatici.sensors.AlertMode

/** Bildirim düğmeleri (Tamam / Ertele) ve ertelenmiş hatırlatmanın yeniden gösterilmesi. */
class ActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getLongExtra(EXTRA_REMINDER, -1)
        val targetId = intent.getLongExtra(EXTRA_TARGET, -1)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_DONE -> markDone(context, reminderId)
                    ACTION_SNOOZE -> snooze(context, reminderId, targetId, SNOOZE_MS)
                    ACTION_FIRE_SNOOZED -> refire(context, reminderId, targetId, intent.getBooleanExtra(EXTRA_DEFERRED, false))
                    ACTION_STOP_TRACKING -> tr.ycy.konumluhatirlatici.tracking.TrackingService.stopAll(context)
                    ACTION_CHECKLIST_OK -> NotificationHelper.cancel(context, NotificationHelper.CHECKLIST_NOTIFICATION_ID)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_DONE = "tr.ycy.konumlu.DONE"
        const val ACTION_SNOOZE = "tr.ycy.konumlu.SNOOZE"
        const val ACTION_FIRE_SNOOZED = "tr.ycy.konumlu.FIRE_SNOOZED"
        const val ACTION_CHECKLIST_OK = "tr.ycy.konumlu.CHECKLIST_OK"
        const val ACTION_STOP_TRACKING = "tr.ycy.konumlu.STOP_TRACKING"
        const val EXTRA_REMINDER = "reminderId"
        const val EXTRA_TARGET = "targetId"
        const val EXTRA_DEFERRED = "deferred"
        const val SNOOZE_MS = 10 * 60_000L

        fun pending(context: Context, action: String, reminderId: Long, targetId: Long, deferred: Boolean = false): PendingIntent {
            val i = Intent(context, ActionReceiver::class.java).setAction(action)
                .putExtra(EXTRA_REMINDER, reminderId)
                .putExtra(EXTRA_TARGET, targetId)
                .putExtra(EXTRA_DEFERRED, deferred)
            val code = (action.hashCode() * 31 + reminderId.toInt())
            return PendingIntent.getBroadcast(context, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        /** Hatırlatmayı tamamlandı say: tek seferlikse kapat ve geofence'ini kaldır. */
        suspend fun markDone(context: Context, reminderId: Long) {
            NotificationHelper.cancel(context, NotificationHelper.reminderNotificationId(reminderId))
            val db = AppDatabase.get(context)
            val r = db.reminders().withTargets(reminderId) ?: return
            if (!r.reminder.recurring) {
                db.reminders().setActive(reminderId, false)
                GeofenceManager(context).unregisterReminder(r)
            }
        }

        /** Telefon sallandığında veya "Ertele"ye basıldığında çağrılır. */
        fun snooze(context: Context, reminderId: Long, targetId: Long, delayMs: Long, deferred: Boolean = false) {
            NotificationHelper.cancel(context, NotificationHelper.reminderNotificationId(reminderId))
            val am = context.getSystemService(AlarmManager::class.java)
            // Tam zamanlı alarm izni gerektirmeyen, Doze'da da çalışan alarm. Birkaç dk kayabilir.
            am.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs,
                pending(context, ACTION_FIRE_SNOOZED, reminderId, targetId, deferred),
            )
            AlertEvents.emit(AlertEvent.Snoozed(reminderId, delayMs))
        }

        private suspend fun refire(context: Context, reminderId: Long, targetId: Long, deferred: Boolean) {
            val db = AppDatabase.get(context)
            val r = db.reminders().withTargets(reminderId) ?: return
            if (!r.reminder.active) return
            val t = r.targets.firstOrNull { it.id == targetId } ?: r.targets.firstOrNull()
            val mode = runCatching { AlertMode.valueOf(Settings(context).lastAlertMode) }
                .getOrDefault(AlertMode.NORMAL).let { if (it == AlertMode.ARACTA_ERTELE) AlertMode.CEPTE else it }
            NotificationHelper.showReminder(
                context, reminderId, t?.id ?: -1,
                t?.name ?: r.reminder.placeName ?: "Hatırlatma",
                r.reminder.task, mode,
                if (deferred) "Az önce araçtaydın, şimdi hatırlatıyorum." else "Ertelenen hatırlatma",
            )
        }
    }
}
