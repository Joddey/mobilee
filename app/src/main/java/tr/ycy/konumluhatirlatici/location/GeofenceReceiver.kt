package tr.ycy.konumluhatirlatici.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofenceStatusCodes
import com.google.android.gms.location.GeofencingEvent
import tr.ycy.konumluhatirlatici.notify.ReminderAlertService

/**
 * Sistem, kullanıcı bir bölgeye girdiğinde/çıktığında bu alıcıyı çağırır.
 * Geofence olayı, Android 12+ arka plandan ön plan servisi başlatma kısıtlamasından
 * muaf tutulur; bu sayede sensörleri birkaç saniye okuyabilen servisi başlatırız.
 */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            Log.e("GeofenceReceiver", GeofenceStatusCodes.getStatusCodeString(event.errorCode))
            return
        }
        val transition = when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> ReminderAlertService.TRANSITION_ENTER
            Geofence.GEOFENCE_TRANSITION_EXIT -> ReminderAlertService.TRANSITION_EXIT
            else -> return
        }
        val ids = event.triggeringGeofences?.map { it.requestId } ?: return
        Log.i("GeofenceReceiver", "Olay: $transition $ids")
        ReminderAlertService.start(context, ids, transition, source = "gps")
    }
}
