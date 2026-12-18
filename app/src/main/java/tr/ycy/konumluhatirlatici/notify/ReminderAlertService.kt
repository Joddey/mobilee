package tr.ycy.konumluhatirlatici.notify

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.SensorManager
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tr.ycy.konumluhatirlatici.sensors.ShakeDetector
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Geofence olayından sonra kısa süre çalışan ön plan servisi.
 *
 * Neden servis? Android 9+ arka plandaki uygulamalara sensör olayı göndermez. Ön plan servisi
 * sayesinde yakınlık, ışık, ivmeölçer, adım ve (mümkünse) mikrofon birkaç saniye okunur,
 * ardından bildirim gösterilir ve 45 sn boyunca "sallayarak erteleme" dinlenir.
 */
class ReminderAlertService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = AtomicInteger(0)
    private var isForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isForeground = try {
            ServiceCompat.startForeground(
                this, NotificationHelper.SERVICE_NOTIFICATION_ID,
                NotificationHelper.serviceNotification(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "Ön plana geçilemedi, sensörsüz devam: ${e.message}")
            false
        }

        val ids = intent?.getStringArrayListExtra(EXTRA_IDS)
        val transition = intent?.getStringExtra(EXTRA_TRANSITION)
        if (ids.isNullOrEmpty() || transition == null) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        val source = intent.getStringExtra(EXTRA_SOURCE) ?: "gps"

        running.incrementAndGet()
        scope.launch {
            try {
                val shown = AlertProcessor(this@ReminderAlertService)
                    .process(ids, transition, source, useSensors = isForeground)
                if (shown.isNotEmpty() && isForeground) listenForShake(shown)
            } catch (e: Exception) {
                Log.e(TAG, "Olay işlenemedi", e)
            } finally {
                running.decrementAndGet()
                stopIfIdle()
            }
        }
        return START_NOT_STICKY
    }

    /** Bildirim geldikten sonra telefon sallanırsa gösterilen hatırlatmaları 10 dk ertele. */
    private suspend fun listenForShake(shown: List<Pair<Long, Long>>) {
        val sm = getSystemService(SensorManager::class.java)
        val shaken = AtomicBoolean(false)
        val detector = ShakeDetector(sm) {
            if (shaken.compareAndSet(false, true)) {
                shown.forEach { (rid, tid) -> ActionReceiver.snooze(this, rid, tid, ActionReceiver.SNOOZE_MS) }
                NotificationHelper.showInfo(this, 9_200, "Ertelendi", "Hatırlatma 10 dakika sonra tekrar gelecek.")
            }
        }
        withContext(Dispatchers.Main) { detector.start() }
        var waited = 0L
        while (!shaken.get() && waited < SHAKE_WINDOW_MS) { delay(250); waited += 250 }
        withContext(Dispatchers.Main) { detector.stop() }
    }

    private fun stopIfIdle() {
        if (running.get() <= 0) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AlertService"
        const val EXTRA_IDS = "ids"
        const val EXTRA_TRANSITION = "transition"
        const val EXTRA_SOURCE = "source"
        const val TRANSITION_ENTER = "giris"
        const val TRANSITION_EXIT = "cikis"
        const val SHAKE_WINDOW_MS = 45_000L

        fun start(context: Context, ids: List<String>, transition: String, source: String) {
            val i = Intent(context, ReminderAlertService::class.java)
                .putStringArrayListExtra(EXTRA_IDS, ArrayList(ids))
                .putExtra(EXTRA_TRANSITION, transition)
                .putExtra(EXTRA_SOURCE, source)
            try {
                ContextCompat.startForegroundService(context, i)
            } catch (e: Exception) {
                // Örn. ForegroundServiceStartNotAllowedException: bildirimi sensörsüz yine de göster.
                Log.w(TAG, "Servis başlatılamadı, WorkManager'a devrediliyor: ${e.message}")
                FallbackAlertWorker.enqueue(context, ids, transition, source)
            }
        }
    }
}

/** Ön plan servisi başlatılamazsa hatırlatma kaybolmasın diye yedek yol. */
class FallbackAlertWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ids = inputData.getStringArray("ids")?.toList() ?: return Result.failure()
        val transition = inputData.getString("transition") ?: return Result.failure()
        val source = inputData.getString("source") ?: "gps"
        AlertProcessor(applicationContext).process(ids, transition, source, useSensors = false)
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context, ids: List<String>, transition: String, source: String) {
            val req = OneTimeWorkRequestBuilder<FallbackAlertWorker>()
                .setInputData(workDataOf("ids" to ids.toTypedArray(), "transition" to transition, "source" to source))
                .build()
            WorkManager.getInstance(context).enqueue(req)
        }
    }
}
