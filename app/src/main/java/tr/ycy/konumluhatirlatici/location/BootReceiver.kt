package tr.ycy.konumluhatirlatici.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Telefon yeniden başlayınca sistem tüm geofence'leri siler; burada yeniden kurarız. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                GeofenceManager(context).reRegisterAll()
                // Açılışta izleme modülleri açıksa servisi yeniden başlat (açılış olayı arka plan kısıtından muaf)
                tr.ycy.konumluhatirlatici.tracking.TrackingService.sync(context)
            } finally {
                pending.finish()
            }
        }
    }
}
