package tr.ycy.konumluhatirlatici.sensing

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import tr.ycy.konumluhatirlatici.data.Place
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal fun Context.hasFine() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

// ===================================================================== BAZ İSTASYONU

/** Telefonun gördüğü bir baz istasyonu hücresi (pasif dinleme: telefon zaten bunları ölçüyor). */
data class CellObs(
    val key: String,
    val radio: String,
    val registered: Boolean,
    val dbm: Int,
    val mcc: String?,
    val mnc: String?,
    val area: Int?,
    val cid: Long?,
    val pci: Int?,
)

object CellScanner {

    /**
     * Görünen hücreleri okur. fresh=true ise modemden taze ölçüm ister (Android 10+),
     * 5 sn'de gelmezse son bilinen listeyi kullanır.
     */
    @SuppressLint("MissingPermission")
    suspend fun scan(context: Context, fresh: Boolean = true): List<CellObs> {
        if (!context.hasFine()) return emptyList()
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return emptyList()
        val infos: List<CellInfo> = try {
            val updated = if (fresh) withTimeoutOrNull(5000) {
                suspendCancellableCoroutine<List<CellInfo>> { cont ->
                    tm.requestCellInfoUpdate(context.mainExecutor, object : TelephonyManager.CellInfoCallback() {
                        override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                            if (cont.isActive) cont.resume(cellInfo)
                        }
                        override fun onError(errorCode: Int, detail: Throwable?) {
                            if (cont.isActive) cont.resume(emptyList())
                        }
                    })
                }
            } else null
            updated?.takeIf { it.isNotEmpty() } ?: tm.allCellInfo ?: emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
        return infos.mapNotNull { toObs(it) }.distinctBy { it.key }
    }

    private fun toObs(ci: CellInfo): CellObs? {
        val reg = ci.isRegistered
        return when (ci) {
            is CellInfoLte -> {
                val id = ci.cellIdentity
                val valid = id.ci != CellInfo.UNAVAILABLE && id.ci > 0
                CellObs(
                    if (valid) "L:${id.tac}:${id.ci}" else "Lp:${id.earfcn}:${id.pci}", "LTE", reg,
                    ci.cellSignalStrength.dbm, id.mccString, id.mncString,
                    if (valid) id.tac else null, if (valid) id.ci.toLong() else null, id.pci,
                )
            }
            is CellInfoNr -> {
                val id = ci.cellIdentity as? CellIdentityNr ?: return null
                val valid = id.nci != CellInfo.UNAVAILABLE_LONG && id.nci > 0
                CellObs(
                    if (valid) "N:${id.tac}:${id.nci}" else "Np:${id.nrarfcn}:${id.pci}", "NR", reg,
                    ci.cellSignalStrength.dbm, id.mccString, id.mncString,
                    if (valid) id.tac else null, if (valid) id.nci else null, id.pci,
                )
            }
            is CellInfoWcdma -> {
                val id = ci.cellIdentity
                val valid = id.cid != CellInfo.UNAVAILABLE && id.cid >= 0
                CellObs(
                    if (valid) "W:${id.lac}:${id.cid}" else "Wp:${id.uarfcn}:${id.psc}", "UMTS", reg,
                    ci.cellSignalStrength.dbm, id.mccString, id.mncString,
                    if (valid) id.lac else null, if (valid) id.cid.toLong() else null, id.psc,
                )
            }
            is CellInfoGsm -> {
                val id = ci.cellIdentity
                if (id.cid == CellInfo.UNAVAILABLE || id.cid < 0) return null
                CellObs("G:${id.lac}:${id.cid}", "GSM", reg, ci.cellSignalStrength.dbm,
                    id.mccString, id.mncString, id.lac, id.cid.toLong(), null)
            }
            else -> null
        }
    }
}

data class CellEstimate(val lat: Double, val lng: Double, val rangeM: Int, val cellKey: String, val source: String)

/**
 * İsteğe bağlı: OpenCellID veritabanından hücrenin koordinatını bulur (ücretsiz anahtar gerekir).
 * Böylece GPS kapalıyken bile kaba bir konum tahmini yapılır ve GPS ile hata karşılaştırılır.
 */
object OpenCellId {
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    private val cache = mutableMapOf<String, CellEstimate?>()

    suspend fun lookup(apiKey: String, obs: CellObs): CellEstimate? = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || obs.cid == null || obs.area == null || obs.mcc == null || obs.mnc == null) return@withContext null
        if (cache.containsKey(obs.key)) return@withContext cache[obs.key]
        val url = "https://opencellid.org/cell/get".toHttpUrl().newBuilder()
            .addQueryParameter("key", apiKey)
            .addQueryParameter("mcc", obs.mcc)
            .addQueryParameter("mnc", obs.mnc)
            .addQueryParameter("lac", obs.area.toString())
            .addQueryParameter("cellid", obs.cid.toString())
            .addQueryParameter("radio", obs.radio)
            .addQueryParameter("format", "json")
            .build()
        val est = runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val o = JsonParser.parseString(r.body?.string().orEmpty()).asJsonObject
                if (o.has("lat") && o.has("lon"))
                    CellEstimate(o["lat"].asDouble, o["lon"].asDouble,
                        if (o.has("range")) o["range"].asInt else 1000, obs.key, "OpenCellID")
                else null
            }
        }.getOrNull()
        cache[obs.key] = est
        est
    }
}

// ===================================================================== WI-FI

data class WifiNow(val enabled: Boolean, val connected: Boolean, val ssid: String?, val bssid: String?, val rssi: Int?)

object WifiReader {
    /** Android 12+ ağ geri çağrısından gelen bilgi (konum bilgisi dahil). */
    @Volatile var fromCallback: WifiNow? = null

    @Volatile var lastScan: List<ScanResult> = emptyList()
    @Volatile var lastScanTime: Long = 0

    @Suppress("DEPRECATION")
    fun current(context: Context): WifiNow {
        val wm = context.applicationContext.getSystemService(WifiManager::class.java)
            ?: return WifiNow(false, false, null, null, null)
        if (!wm.isWifiEnabled) return WifiNow(false, false, null, null, null)
        fromCallback?.let { return it.copy(enabled = true) }
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val onWifi = cm?.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val info = runCatching { wm.connectionInfo }.getOrNull()
        val bssid = info?.bssid?.takeIf { it != "02:00:00:00:00:00" && it.isNotBlank() }
        val connected = onWifi || (info != null && info.networkId != -1 && bssid != null)
        return WifiNow(true, connected, if (connected) clean(info?.ssid) else null, if (connected) bssid else null, info?.rssi)
    }

    fun clean(s: String?): String? =
        s?.removePrefix("\"")?.removeSuffix("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }

    @SuppressLint("MissingPermission")
    fun scanResults(context: Context): List<ScanResult> = try {
        context.applicationContext.getSystemService(WifiManager::class.java)?.scanResults ?: emptyList()
    } catch (e: SecurityException) {
        emptyList()
    }

    /** Android tarama sıklığını kısıtlar (arka planda 30 dk'da 1). Başarısız olursa sorun değil. */
    @Suppress("DEPRECATION")
    fun requestScan(context: Context): Boolean = try {
        context.applicationContext.getSystemService(WifiManager::class.java)?.startScan() == true
    } catch (e: Exception) {
        false
    }
}

// ===================================================================== YER İMZALARI

/** Bir yerin "sinyal parmak izi": orada görülen Wi-Fi ağları ve baz istasyonları. */
data class PlaceSignals(
    val placeId: Long,
    val placeName: String,
    val wifiSsid: String? = null,
    val wifiBssid: String? = null,
    val bssids: Set<String> = emptySet(),
    val cells: Set<String> = emptySet(),
    val learnedAt: Long = System.currentTimeMillis(),
) {
    val hasWifi get() = wifiSsid != null || wifiBssid != null || bssids.isNotEmpty()
    val hasCells get() = cells.isNotEmpty()
    fun summary(): String = buildString {
        append("Wi-Fi: ").append(wifiSsid ?: "—")
        append(" • ${bssids.size} erişim noktası • ${cells.size} baz istasyonu")
    }
}

object SignalStore {
    private val gson = Gson()
    val all = MutableStateFlow<Map<Long, PlaceSignals>>(emptyMap())
    private var loaded = false

    private fun file(context: Context) = File(context.filesDir, "yer_sinyalleri.json")

    @Synchronized
    fun load(context: Context): Map<Long, PlaceSignals> {
        if (loaded) return all.value
        val type = object : TypeToken<List<PlaceSignals>>() {}.type
        val list: List<PlaceSignals> = runCatching {
            gson.fromJson<List<PlaceSignals>>(file(context).readText(), type)
        }.getOrNull() ?: emptyList()
        all.value = list.associateBy { it.placeId }
        loaded = true
        return all.value
    }

    fun get(context: Context, placeId: Long): PlaceSignals? = load(context)[placeId]

    @Synchronized
    fun save(context: Context, s: PlaceSignals) {
        val m = load(context).toMutableMap()
        m[s.placeId] = s
        all.value = m
        runCatching { file(context).writeText(gson.toJson(m.values.toList())) }
    }

    @Synchronized
    fun remove(context: Context, placeId: Long) {
        val m = load(context).toMutableMap()
        if (m.remove(placeId) != null) {
            all.value = m
            runCatching { file(context).writeText(gson.toJson(m.values.toList())) }
        }
    }
}

/** "Bu yerin sinyallerini öğren": kullanıcı o yerdeyken ~20 sn Wi-Fi ve baz istasyonlarını toplar. */
object SignalLearner {
    suspend fun learn(context: Context, place: Place, durationMs: Long = 20_000, onProgress: (String) -> Unit): PlaceSignals {
        val wifi = WifiReader.current(context)
        WifiReader.requestScan(context)
        val cells = mutableSetOf<String>()
        val bssids = mutableMapOf<String, Int>()
        val start = System.currentTimeMillis()
        var round = 0
        while (System.currentTimeMillis() - start < durationMs) {
            round++
            CellScanner.scan(context, fresh = true).forEach { cells += it.key }
            WifiReader.scanResults(context).forEach { sr ->
                @Suppress("DEPRECATION") val b = sr.BSSID
                if (b != null && sr.level > -85) bssids[b] = maxOf(bssids[b] ?: -200, sr.level)
            }
            val left = ((durationMs - (System.currentTimeMillis() - start)) / 1000).coerceAtLeast(0)
            onProgress("Dinleniyor… ${cells.size} baz istasyonu, ${bssids.size} Wi-Fi erişim noktası (${left} sn)")
            delay(4000)
        }
        val old = SignalStore.get(context, place.id)
        val topBssids = bssids.entries.sortedByDescending { it.value }.take(20).map { it.key }.toSet()
        val s = PlaceSignals(
            placeId = place.id,
            placeName = place.name,
            wifiSsid = wifi.ssid ?: old?.wifiSsid,
            wifiBssid = wifi.bssid ?: old?.wifiBssid,
            bssids = (old?.bssids ?: emptySet()) + topBssids,
            cells = (old?.cells ?: emptySet()) + cells,
        )
        SignalStore.save(context, s)
        return s
    }
}
