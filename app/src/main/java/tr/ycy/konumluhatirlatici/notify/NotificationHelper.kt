package tr.ycy.konumluhatirlatici.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import tr.ycy.konumluhatirlatici.MainActivity
import tr.ycy.konumluhatirlatici.R
import tr.ycy.konumluhatirlatici.sensors.AlertMode

/**
 * Ortama duyarlı bildirim. Android'de kanalın ses/titreşim ayarı sonradan değiştirilemediği için
 * her kip ayrı bir kanaldır. "Yüksek" kip alarm ses akışını kullanır (genelde daha yüksek ayarlıdır).
 */
object NotificationHelper {

    const val CH_NORMAL = "hatirlatma_normal"
    const val CH_POCKET = "hatirlatma_cepte"
    const val CH_LOUD = "hatirlatma_yuksek"
    const val CH_CHECKLIST = "evden_cikis"
    const val CH_SERVICE = "arka_plan"

    const val CHECKLIST_NOTIFICATION_ID = 9_001
    const val SERVICE_NOTIFICATION_ID = 9_002

    private val VIB_SHORT = longArrayOf(0, 200)
    private val VIB_STRONG = longArrayOf(0, 500, 200, 500, 200, 500)
    private val VIB_LONG = longArrayOf(0, 800, 300, 800, 300, 800, 300, 800)

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val notifSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val notifAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

        fun ch(id: String, name: String, desc: String, vib: LongArray?, attrs: AudioAttributes?, importance: Int) =
            NotificationChannel(id, name, importance).apply {
                description = desc
                if (vib != null) { enableVibration(true); vibrationPattern = vib } else enableVibration(false)
                if (attrs != null) setSound(notifSound, attrs) else setSound(null, null)
            }

        nm.createNotificationChannels(listOf(
            ch(CH_NORMAL, "Hatırlatma (normal)", "Telefon elde, sessiz ortam", VIB_SHORT, notifAttrs, NotificationManager.IMPORTANCE_HIGH),
            ch(CH_POCKET, "Hatırlatma (cepte)", "Telefon cepte veya çantada", VIB_STRONG, notifAttrs, NotificationManager.IMPORTANCE_HIGH),
            ch(CH_LOUD, "Hatırlatma (gürültülü ortam)", "Ortam gürültülü, daha yüksek ses", VIB_LONG, alarmAttrs, NotificationManager.IMPORTANCE_HIGH),
            ch(CH_CHECKLIST, "Evden çıkış listesi", "Evden çıkarken kontrol listesi", VIB_STRONG, notifAttrs, NotificationManager.IMPORTANCE_HIGH),
            ch(CH_SERVICE, "Arka plan kontrolü", "Bölgeye girildiğinde sensörler kısa süre okunur", null, null, NotificationManager.IMPORTANCE_MIN),
        ))
    }

    fun channelFor(mode: AlertMode) = when (mode) {
        AlertMode.CEPTE -> CH_POCKET
        AlertMode.YUKSEK -> CH_LOUD
        else -> CH_NORMAL
    }

    fun serviceNotification(context: Context): Notification =
        NotificationCompat.Builder(context, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Konum olayı işleniyor")
            .setContentText("Ortam sensörleri birkaç saniye okunuyor…")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build()

    fun reminderNotificationId(reminderId: Long) = (reminderId % 100_000).toInt() + 1

    fun showReminder(
        context: Context,
        reminderId: Long,
        targetId: Long,
        placeName: String,
        task: String,
        mode: AlertMode,
        contextLine: String?,
    ) {
        if (!canNotify(context)) return
        val nid = reminderNotificationId(reminderId)
        val open = PendingIntent.getActivity(
            context, nid,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_ROUTE, "compass/$targetId"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val done = ActionReceiver.pending(context, ActionReceiver.ACTION_DONE, reminderId, targetId)
        val snooze = ActionReceiver.pending(context, ActionReceiver.ACTION_SNOOZE, reminderId, targetId)

        val big = buildString {
            append(task)
            if (contextLine != null) append("\n\n").append(contextLine)
            append("\nTelefonu sallayarak 10 dk erteleyebilirsin.")
        }
        val n = NotificationCompat.Builder(context, channelFor(mode))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("📍 $placeName")
            .setContentText(task)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "Tamam", done)
            .addAction(0, "10 dk ertele", snooze)
            .build()
        NotificationManagerCompat.from(context).notify(nid, n)
    }

    fun showChecklist(context: Context, items: List<String>, mode: AlertMode, via: String? = null) {
        if (!canNotify(context)) return
        val open = PendingIntent.getActivity(
            context, CHECKLIST_NOTIFICATION_ID,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_ROUTE, "checklist"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val ok = ActionReceiver.pending(context, ActionReceiver.ACTION_CHECKLIST_OK, -1, -1)
        val text = items.joinToString(", ") + "?"
        val channel = if (mode == AlertMode.YUKSEK) CH_LOUD else CH_CHECKLIST
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("🚪 Evden çıkıyorsun")
            .setSubText(via?.let { "Algılayan: $it" })
            .setContentText(text)
            .setStyle(NotificationCompat.InboxStyle().also { s -> items.forEach { s.addLine("☐ $it") } })
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "Hepsi yanımda", ok)
            .build()
        NotificationManagerCompat.from(context).notify(CHECKLIST_NOTIFICATION_ID, n)
    }

    fun trackingNotification(context: Context, modules: String = ""): Notification {
        val open = PendingIntent.getActivity(
            context, 9_003,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_ROUTE, "map"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = ActionReceiver.pending(context, ActionReceiver.ACTION_STOP_TRACKING, -1, -1)
        return NotificationCompat.Builder(context, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Konum izleme açık")
            .setContentText(modules.ifBlank { "Önünden geçtiğin yerler izleniyor" })
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Durdur", stop)
            .build()
    }

    /** Takip modunda bir yerin yakınından geçilince çalan alarm. */
    fun showPoiAlarm(context: Context, poi: tr.ycy.konumluhatirlatici.tracking.Poi,
                     reminders: List<tr.ycy.konumluhatirlatici.data.Reminder>, distanceM: Float) {
        if (!canNotify(context)) return
        val nid = 7_000 + (poi.key.hashCode() and 0x3FF)
        val open = PendingIntent.getActivity(
            context, nid,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_ROUTE, "map"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val typeName = poi.type.replaceFirstChar { it.uppercase() }
        val text = if (reminders.isEmpty()) "$typeName ${distanceM.toInt()} m yakınında"
        else reminders.joinToString(" • ") { it.task }
        val b = NotificationCompat.Builder(context, CH_LOUD)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("📍 ${poi.name}")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                if (reminders.isEmpty()) text else "$text\n\n$typeName ${distanceM.toInt()} m yakınında"))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(open)
            .setAutoCancel(true)
        reminders.singleOrNull()?.let {
            b.addAction(0, "Tamam, aldım", ActionReceiver.pending(context, ActionReceiver.ACTION_DONE, it.id, -1))
        }
        NotificationManagerCompat.from(context).notify(nid, b.build())
    }

    fun showInfo(context: Context, id: Int, title: String, text: String) {
        if (!canNotify(context)) return
        val n = NotificationCompat.Builder(context, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setTimeoutAfter(5 * 60_000)
            .build()
        NotificationManagerCompat.from(context).notify(id, n)
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)

    fun canNotify(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED || android.os.Build.VERSION.SDK_INT < 33
}
