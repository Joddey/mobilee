package tr.ycy.konumluhatirlatici.tracking

import android.annotation.SuppressLint
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.location.Location
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Place
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.data.TriggerLog
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.location.PlaceFinder
import tr.ycy.konumluhatirlatici.notify.AlertEvent
import tr.ycy.konumluhatirlatici.notify.AlertEvents
import tr.ycy.konumluhatirlatici.notify.NotificationHelper
import tr.ycy.konumluhatirlatici.sensing.CellScanner
import tr.ycy.konumluhatirlatici.sensing.Method
import tr.ycy.konumluhatirlatici.sensing.OpenCellId
import tr.ycy.konumluhatirlatici.sensing.PlaceTracker
import tr.ycy.konumluhatirlatici.sensing.Sensing
import tr.ycy.konumluhatirlatici.sensing.SignalStore
import tr.ycy.konumluhatirlatici.sensing.WifiNow
import tr.ycy.konumluhatirlatici.sensing.WifiReader
import tr.ycy.konumluhatirlatici.sensors.AlertMode
import java.util.Calendar

/** Haritadan çekilen ya da kayıtlı bir nokta (market, eczane, fırın ...). */
data class Poi(val name: String, val type: String, val lat: Double, val lng: Double, val saved: Boolean = false) {
    val key: String get() = "$type|${"%.5f".format(java.util.Locale.US, lat)}|${"%.5f".format(java.util.Locale.US, lng)}"
}

/** Harita ekranı ile izleme servisinin ortak durumu. */
object PoiStore {
    val pois = MutableStateFlow<List<Poi>>(emptyList())
    /** Market alarmı (önünden geçince çal) açık ve servis çalışıyor mu */
    val running = MutableStateFlow(false)
    /** İzleme servisi (herhangi bir modül) çalışıyor mu */
    val serviceOn = MutableStateFlow(false)
    val location = MutableStateFlow<Location?>(null)
    val status = MutableStateFlow<String?>(null)
    val lastAlarm = MutableStateFlow<String?>(null)
    val loading = MutableStateFlow(false)

    private val mutex = Mutex()

    /** Seçili türlerdeki yerleri getirir: kayıtlı yerler + OpenStreetMap (yedekli, önbellekli). */
    suspend fun refresh(context: Context, lat: Double, lng: Double, radiusM: Int = 1500) = mutex.withLock {
        val types = Settings(context).trackTypes.toList()
        if (types.isEmpty()) { status.value = "Hiç yer türü seçili değil."; return@withLock }
        loading.value = true
        status.value = "Yakındaki yerler aranıyor…"
        val r = PlaceFinder.search(context, types, lat, lng, radiusM)
        val saved = AppDatabase.get(context).places().all()
            .filter { it.type in types }
            .map { Poi(it.name, it.type, it.lat, it.lng, saved = true) }
        val found = r.items.map { Poi(it.name, it.type, it.lat, it.lng) }
        val list = (saved + found).distinctBy { it.key }
        loading.value = false
        if (list.isNotEmpty() || r.error == null) pois.value = list
        status.value = when {
            found.isEmpty() && r.error != null ->
                "⚠ ${r.error}" + if (saved.isNotEmpty()) " • ${saved.size} kayıtlı yerin gösteriliyor" else
                    " • Haritaya uzun basarak yer ekleyebilirsin"
            list.isEmpty() -> "Bu çevrede seçili türde yer bulunamadı. Haritaya uzun basarak ekleyebilirsin."
            else -> "${list.size} yer • kaynak: ${r.source}" + if (saved.isNotEmpty()) " + ${saved.size} kayıtlı" else ""
        }
    }

    /** Haritadan elle eklenen yeri hemen listeye koy. */
    fun addLocal(p: Poi) { pois.value = (pois.value + p).distinctBy { it.key } }
}

/**
 * KONUM İZLEME SERVİSİ — dört bağımsız modül, Ayarlar'dan açılıp kapanır:
 *  1. Market alarmı: her konum güncellemesinde yakındaki marketlere uzaklık ölçülür
 *  2. GPS ile yer algılama: kayıtlı yerlere giriş/çıkış
 *  3. Wi-Fi ile yer algılama: o yerin Wi-Fi ağına bağlanma/kopma + pasif tarama sonuçları
 *  4. Baz istasyonu ile yer algılama: görünen hücrelerin o yerin parmak iziyle eşleşmesi
 * 2-4 aynı anda açıkken hangisinin önce algıladığı Karşılaştırma ekranında görülür.
 */
class TrackingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var fused: FusedLocationProviderClient
    private lateinit var tracker: PlaceTracker
    @Volatile private var refreshing = false
    private var lastFetch: Location? = null
    private val alerted = mutableMapOf<String, Long>()

    private var gpsOn = false
    private var gpsHighAccuracy = false
    private var wifiCb: ConnectivityManager.NetworkCallback? = null
    private var scanReceiver: BroadcastReceiver? = null
    private var tickJob: Job? = null
    private var lastServingCell: String? = null

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            r.lastLocation?.let { onLocation(it) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        fused = LocationServices.getFusedLocationProviderClient(this)
        tracker = PlaceTracker(this)
        SignalStore.load(this)
        tr.ycy.konumluhatirlatici.sensing.DetectionLog.load(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val s = Settings(this)
        if (!s.anyMonitorOn()) { stopSelf(); return START_NOT_STICKY }
        try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, NotificationHelper.trackingNotification(this, modulesText(s)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (e: Exception) {
            Log.e(TAG, "İzleme başlatılamadı", e)
            stopSelf()
            return START_NOT_STICKY
        }
        configure(s)
        return START_STICKY
    }

    private fun modulesText(s: Settings) = listOfNotNull(
        "market alarmı".takeIf { s.trackingEnabled },
        "GPS".takeIf { s.monitorGps },
        "Wi-Fi".takeIf { s.monitorWifi },
        "baz istasyonu".takeIf { s.monitorCell },
    ).joinToString(", ")

    /** Ayarlara göre modülleri açar/kapatır. Tekrar çağrılabilir. */
    @SuppressLint("MissingPermission")
    private fun configure(s: Settings) {
        PoiStore.serviceOn.value = true
        PoiStore.running.value = s.trackingEnabled

        // ---- GPS (market alarmı veya GPS ile yer algılama)
        val wantGps = s.trackingEnabled || s.monitorGps
        val wantHigh = s.trackingEnabled
        if (gpsOn && (!wantGps || wantHigh != gpsHighAccuracy)) {
            fused.removeLocationUpdates(locationCallback); gpsOn = false
        }
        if (wantGps && !gpsOn) {
            val req = if (wantHigh)
                LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 4000).setMinUpdateIntervalMillis(2000).build()
            else
                LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 10_000).setMinUpdateIntervalMillis(5000).build()
            runCatching { fused.requestLocationUpdates(req, locationCallback, Looper.getMainLooper()) }
            gpsOn = true
            gpsHighAccuracy = wantHigh
        }
        if (!wantGps) Sensing.gpsLine.value = "Kapalı"

        // ---- Wi-Fi
        if (s.monitorWifi && wifiCb == null) startWifi()
        if (!s.monitorWifi && wifiCb != null) stopWifi()
        if (!s.monitorWifi) Sensing.wifiLine.value = "Kapalı"
        if (!s.monitorCell) Sensing.cellLine.value = "Kapalı"

        // ---- Wi-Fi ve baz istasyonu için periyodik değerlendirme
        if ((s.monitorWifi || s.monitorCell) && tickJob?.isActive != true) {
            tickJob = scope.launch {
                var n = 0
                while (isActive) {
                    val st = Settings(this@TrackingService)
                    if (st.monitorWifi && n % 2 == 0) runCatching { evaluateWifi() }
                    if (st.monitorWifi && n % 24 == 0) WifiReader.requestScan(this@TrackingService)
                    if (st.monitorCell && n % 3 == 0) runCatching { evaluateCell(st) }
                    n++
                    delay(5000)
                }
            }
        }
        if (!s.monitorWifi && !s.monitorCell) { tickJob?.cancel(); tickJob = null }
    }

    // ===================================================================== GPS

    private fun onLocation(loc: Location) {
        PoiStore.location.value = loc
        val s = Settings(this)
        Sensing.gpsLine.value = "%.5f, %.5f ±%d m".format(java.util.Locale.US, loc.latitude, loc.longitude, loc.accuracy.toInt())
        if (loc.accuracy > 150f) return

        if (s.monitorGps && loc.accuracy <= 80f) scope.launch {
            val places = AppDatabase.get(this@TrackingService).places().all()
            places.forEach { p ->
                val d = LocationHelper.distanceM(loc.latitude, loc.longitude, p.lat, p.lng)
                val vote = when {
                    d <= p.radiusM -> true
                    d > p.radiusM + 40 -> false
                    else -> null
                }
                tracker.vote(Method.GPS, p, vote, "${d.toInt()} m (±${loc.accuracy.toInt()})")
            }
        }

        if (!s.trackingEnabled) return

        // Yeni bölgeye gelindiyse yakındaki yerleri tazele (sunucuları yormamak için 1,2 km'de bir)
        val lf = lastFetch
        if (!refreshing && (lf == null || lf.distanceTo(loc) > 1200f || PoiStore.pois.value.isEmpty())) {
            refreshing = true
            lastFetch = loc
            scope.launch {
                runCatching { PoiStore.refresh(this@TrackingService, loc.latitude, loc.longitude) }
                refreshing = false
            }
        }

        val radius = s.alarmRadiusM
        val cooldown = if (s.demoMode) 30_000L else 30 * 60_000L
        val now = System.currentTimeMillis()
        val nearest = PoiStore.pois.value
            .map { it to LocationHelper.distanceM(loc.latitude, loc.longitude, it.lat, it.lng) }
            .filter { it.second <= radius && now - (alerted[it.first.key] ?: 0L) > cooldown }
            .minByOrNull { it.second } ?: return
        alerted[nearest.first.key] = now
        scope.launch { poiAlarm(nearest.first, nearest.second) }
    }

    private suspend fun poiAlarm(p: Poi, distance: Float) {
        val settings = Settings(this)
        val db = AppDatabase.get(this)
        val now = System.currentTimeMillis()
        val reminders = db.reminders().activeWithTargets().map { it.reminder }.filter {
            it.placeType == p.type && it.trigger == Reminder.TRIGGER_ENTER &&
                Days.matchesToday(it.day) && now - it.lastFiredAt > 60_000L
        }
        if (reminders.isEmpty() && settings.alarmOnlyWithReminder) return

        NotificationHelper.showPoiAlarm(this, p, reminders, distance)
        reminders.forEach { db.reminders().markFired(it.id, now) }

        val cal = Calendar.getInstance()
        val task = reminders.joinToString { it.task }.ifEmpty { "${p.type} yakınında" }
        db.logs().insert(TriggerLog(
            reminderId = reminders.firstOrNull()?.id, task = task, placeName = p.name, placeType = p.type,
            weekday = Days.todayIndex(cal), hour = cal.get(Calendar.HOUR_OF_DAY), kind = "yakinlik",
        ))
        PoiStore.lastAlarm.value = "${p.name} • ${distance.toInt()} m • $task"
        AlertEvents.emit(AlertEvent.Fired(task, p.name, AlertMode.YUKSEK, null, "harita-takip"))
    }

    // ===================================================================== WI-FI

    private fun startWifi() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val cb: ConnectivityManager.NetworkCallback =
            if (Build.VERSION.SDK_INT >= 31) WifiCbS(::onWifiCaps, ::onWifiLost) else WifiCbLegacy(::onWifiCaps, ::onWifiLost)
        runCatching { cm.registerNetworkCallback(req, cb) }.onSuccess { wifiCb = cb }

        // Pasif dinleme: başka bir uygulama veya sistem tarama yaptığında sonuçları biz de alırız
        val rcv = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                WifiReader.lastScan = WifiReader.scanResults(c)
                WifiReader.lastScanTime = System.currentTimeMillis()
                scope.launch { runCatching { evaluateWifi() } }
            }
        }
        ContextCompat.registerReceiver(this, rcv, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        scanReceiver = rcv
        WifiReader.requestScan(this)
    }

    private fun stopWifi() {
        val cm = getSystemService(ConnectivityManager::class.java)
        wifiCb?.let { cb -> runCatching { cm?.unregisterNetworkCallback(cb) } }
        wifiCb = null
        scanReceiver?.let { runCatching { unregisterReceiver(it) } }
        scanReceiver = null
        WifiReader.fromCallback = null
    }

    private fun onWifiCaps(caps: NetworkCapabilities) {
        val info = caps.transportInfo as? WifiInfo ?: return
        val bssid = info.bssid?.takeIf { it != "02:00:00:00:00:00" }
        WifiReader.fromCallback = WifiNow(true, true, WifiReader.clean(info.ssid), bssid, info.rssi)
        scope.launch { runCatching { evaluateWifi() } }
    }

    private fun onWifiLost() {
        WifiReader.fromCallback = null
        scope.launch { runCatching { evaluateWifi() } }
    }

    private suspend fun evaluateWifi() {
        val now = WifiReader.current(this)
        val fresh = System.currentTimeMillis() - WifiReader.lastScanTime < 3 * 60_000
        @Suppress("DEPRECATION")
        val seen = if (fresh) WifiReader.lastScan.filter { it.level > -85 }.mapNotNull { it.BSSID }.toSet() else emptySet()
        Sensing.wifiLine.value = when {
            !now.enabled -> "Wi-Fi kapalı (karar verilemiyor)"
            now.connected -> "Bağlı: ${now.ssid ?: "?"} (${now.rssi ?: "?"} dBm)" + if (fresh) " • taramada ${seen.size} ağ" else ""
            else -> "Bağlı değil" + if (fresh) " • taramada ${seen.size} ağ" else ""
        }
        val signals = SignalStore.load(this)
        val places = AppDatabase.get(this).places().all()
        for (p in places) {
            val sig = signals[p.id] ?: continue
            if (!sig.hasWifi) continue
            val connMatch = now.connected && (
                (sig.wifiBssid != null && now.bssid.equals(sig.wifiBssid, ignoreCase = true)) ||
                    (sig.wifiSsid != null && now.ssid == sig.wifiSsid))
            val scanHits = seen.count { b -> sig.bssids.any { it.equals(b, ignoreCase = true) } }
            val vote: Boolean? = when {
                !now.enabled -> null
                connMatch || scanHits >= 2 -> true
                else -> false
            }
            val detail = (if (connMatch) "ağa bağlı" else "ağa bağlı değil") + if (fresh) ", taramada $scanHits tanıdık" else ""
            tracker.vote(Method.WIFI, p, vote, detail, needIn = 1, needOut = 2)
        }
    }

    // ===================================================================== BAZ İSTASYONU

    private suspend fun evaluateCell(s: Settings) {
        val cells = CellScanner.scan(this, fresh = true)
        Sensing.cells.value = cells
        if (cells.isEmpty()) { Sensing.cellLine.value = "Hücre bilgisi alınamadı (SIM yok veya izin)"; return }
        val serving = cells.filter { it.registered }
        Sensing.cellLine.value = "Bağlı: ${serving.joinToString { "${it.radio} ${it.key} (${it.dbm} dBm)" }.ifEmpty { "?" }} • toplam ${cells.size} hücre"

        // İsteğe bağlı OpenCellID konum tahmini (bağlı hücre değişince)
        val main = serving.firstOrNull { it.cid != null }
        if (main != null && main.key != lastServingCell && s.openCellIdKey.isNotBlank()) {
            lastServingCell = main.key
            Sensing.cellEstimate.value = OpenCellId.lookup(s.openCellIdKey, main)
        }

        val keys = cells.map { it.key }.toSet()
        val servingKeys = serving.map { it.key }.toSet()
        val signals = SignalStore.load(this)
        val places = AppDatabase.get(this).places().all()
        for (p in places) {
            val sig = signals[p.id] ?: continue
            if (!sig.hasCells) continue
            val hits = keys.count { it in sig.cells }
            val ratio = hits.toDouble() / keys.size
            val servingIn = servingKeys.any { it in sig.cells }
            val vote: Boolean? = when {
                servingIn || ratio >= 0.4 -> true
                ratio < 0.15 -> false
                else -> null
            }
            tracker.vote(Method.CELL, p, vote,
                "eşleşme %${(ratio * 100).toInt()} ($hits/${keys.size})${if (servingIn) ", bağlı hücre tanıdık" else ""}",
                needIn = 1, needOut = 2)

            // Kendi kendine öğrenme: Wi-Fi bu yerde olduğumuzu söylüyorsa görülen hücreleri imzaya ekle
            if (Sensing.placeStates.value["wifi|${p.id}"] == true && !sig.cells.containsAll(keys) && sig.cells.size < 80) {
                SignalStore.save(this, sig.copy(cells = sig.cells + keys))
            }
        }
    }

    override fun onDestroy() {
        if (gpsOn) fused.removeLocationUpdates(locationCallback)
        gpsOn = false
        stopWifi()
        tickJob?.cancel()
        PoiStore.running.value = false
        PoiStore.serviceOn.value = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TrackingService"
        const val NOTIF_ID = 9_003

        /** Ayarlara göre servisi başlatır, yeniden yapılandırır ya da durdurur. */
        fun sync(context: Context) {
            if (Settings(context).anyMonitorOn()) {
                runCatching { ContextCompat.startForegroundService(context, Intent(context, TrackingService::class.java)) }
                    .onFailure { Log.e(TAG, "Servis başlatılamadı", it) }
            } else {
                context.stopService(Intent(context, TrackingService::class.java))
                PoiStore.running.value = false
                PoiStore.serviceOn.value = false
            }
        }

        fun start(context: Context) {
            Settings(context).trackingEnabled = true
            sync(context)
        }

        fun stop(context: Context) {
            Settings(context).trackingEnabled = false
            sync(context)
        }

        /** Bildirimdeki "Durdur": tüm izleme modüllerini kapatır. */
        fun stopAll(context: Context) {
            Settings(context).apply {
                trackingEnabled = false; monitorGps = false; monitorWifi = false; monitorCell = false
            }
            sync(context)
        }
    }
}

@RequiresApi(31)
private class WifiCbS(
    val onCaps: (NetworkCapabilities) -> Unit,
    val onLostCb: () -> Unit,
) : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = onCaps(caps)
    override fun onLost(network: Network) = onLostCb()
}

private class WifiCbLegacy(
    val onCaps: (NetworkCapabilities) -> Unit,
    val onLostCb: () -> Unit,
) : ConnectivityManager.NetworkCallback() {
    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = onCaps(caps)
    override fun onLost(network: Network) = onLostCb()
}
