package tr.ycy.konumluhatirlatici.location

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.location.Location
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * DEMO MODU — Sınıfta markete gidemediğimiz için GPS verisinin KAYNAĞINI değiştirir.
 *
 * Uygulama, Geliştirici Seçenekleri > "Sahte konum uygulaması seç" menüsünden seçilmelidir.
 * Fused Location Provider "mock mode"a alınır ve konum buradan beslenir. Geofence algılama,
 * sensör kontrolleri ve bildirim gerçek kullanımdakiyle aynı kod yolundan geçer.
 */
object MockLocationController {

    private const val TAG = "MockLocation"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var feederJob: Job? = null
    private var keepAlive: LocationCallback? = null

    private val _position = MutableStateFlow<Location?>(null)
    val position: StateFlow<Location?> = _position

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active

    /** Bu uygulama sahte konum uygulaması olarak seçilmiş mi? */
    fun isSelectedAsMockApp(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        return try {
            ops.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), context.packageName
            ) == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun start(context: Context, startLat: Double, startLng: Double): Result<Unit> = runCatching {
        val fused = LocationServices.getFusedLocationProviderClient(context)
        fused.setMockMode(true).await()
        _active.value = true
        // Fused sağlayıcının aktif kalması için konum isteği: geofence değerlendirmesi hızlanır.
        if (keepAlive == null) {
            val cb = object : LocationCallback() {
                override fun onLocationResult(r: LocationResult) {}
            }
            val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000).build()
            fused.requestLocationUpdates(req, cb, Looper.getMainLooper()).await()
            keepAlive = cb
        }
        _position.value = makeLocation(startLat, startLng)
        startFeeder(context)
    }

    @SuppressLint("MissingPermission")
    suspend fun stop(context: Context) {
        feederJob?.cancel()
        feederJob = null
        val fused = LocationServices.getFusedLocationProviderClient(context)
        keepAlive?.let { runCatching { fused.removeLocationUpdates(it).await() } }
        keepAlive = null
        runCatching { fused.setMockMode(false).await() }
        _active.value = false
        _position.value = null
    }

    /** Simülasyon bitince sanal konumu temizle (sahte konum modu açık değilse). */
    fun clearIfNotMocking() {
        if (!_active.value) _position.value = null
    }

    /** Konumu anında bir noktaya taşır ("ışınlanma"). */
    fun jumpTo(lat: Double, lng: Double) {
        _position.value = makeLocation(lat, lng)
    }

    /**
     * Hedefe doğru yürüyüşü canlandırır (pusula ekranında mesafenin azaldığı görülsün diye).
     * @param seconds yürüyüş süresi
     */
    fun walkTo(lat: Double, lng: Double, seconds: Int = 12): Job = scope.launch {
        val from = _position.value ?: run { jumpTo(lat, lng); return@launch }
        val steps = (seconds * 2).coerceAtLeast(1)
        for (i in 1..steps) {
            val f = i / steps.toDouble()
            _position.value = makeLocation(
                from.latitude + (lat - from.latitude) * f,
                from.longitude + (lng - from.longitude) * f,
            )
            delay(500)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startFeeder(context: Context) {
        if (feederJob?.isActive == true) return
        val fused = LocationServices.getFusedLocationProviderClient(context)
        feederJob = scope.launch {
            while (isActive) {
                _position.value?.let { p ->
                    // Her seferinde yeni zaman damgası: sağlayıcı eski konumu reddetmesin.
                    val fresh = makeLocation(p.latitude, p.longitude)
                    runCatching { fused.setMockLocation(fresh).await() }
                        .onFailure { Log.w(TAG, "setMockLocation başarısız: ${it.message}") }
                }
                delay(1000)
            }
        }
    }

    private fun makeLocation(lat: Double, lng: Double) = Location("fused").apply {
        latitude = lat
        longitude = lng
        accuracy = 5f
        altitude = 800.0
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    /** Bir noktadan belirli yön ve mesafedeki noktayı hesaplar (evden çıkış senaryosu için). */
    fun offset(lat: Double, lng: Double, meters: Double, bearingDeg: Double): Pair<Double, Double> {
        val r = 6_371_000.0
        val br = Math.toRadians(bearingDeg)
        val la1 = Math.toRadians(lat)
        val lo1 = Math.toRadians(lng)
        val d = meters / r
        val la2 = Math.asin(Math.sin(la1) * Math.cos(d) + Math.cos(la1) * Math.sin(d) * Math.cos(br))
        val lo2 = lo1 + Math.atan2(
            Math.sin(br) * Math.sin(d) * Math.cos(la1),
            Math.cos(d) - Math.sin(la1) * Math.sin(la2)
        )
        return Math.toDegrees(la2) to Math.toDegrees(lo2)
    }
}
