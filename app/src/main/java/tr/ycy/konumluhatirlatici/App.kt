package tr.ycy.konumluhatirlatici

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.location.GeofenceManager
import tr.ycy.konumluhatirlatici.notify.NotificationHelper

class App : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        // Play Services güncellemesi, veri temizleme vb. durumlarda geofence'ler silinebilir.
        appScope.launch { GeofenceManager(this@App).reRegisterAll() }
    }
}
