package tr.ycy.konumluhatirlatici.location

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

/**
 * Yakındaki yerleri (market, eczane ...) OpenStreetMap verisinden bulur. Anahtar gerektirmez.
 *
 * Herkese açık Overpass sunucuları sık sık yoğunluktan hata veriyor; bu yüzden:
 *  1. Tüm türler TEK sorguda istenir (daha az istek = daha az engellenme)
 *  2. Sırayla birkaç Overpass sunucusu denenir
 *  3. Hepsi başarısızsa Photon (komoot) ters arama yedeği kullanılır
 *  4. Başarılı sonuçlar 7 gün önbelleğe alınır; internet yoksa önbellek gösterilir
 *
 * Gizlilik: konum ~100 m'ye yuvarlanarak gönderilir; dil modeline hiç koordinat gitmez.
 */
object PlaceFinder {

    data class Candidate(val name: String, val lat: Double, val lng: Double, val distanceM: Float, val type: String = "")

    data class Result(val items: List<Candidate>, val source: String, val error: String? = null)

    /** EVREN'in yer_turu değeri -> OSM etiketleri */
    val osmTags: Map<String, List<String>> = mapOf(
        "market" to listOf("shop=supermarket", "shop=convenience", "shop=greengrocer"),
        "eczane" to listOf("amenity=pharmacy"),
        "fırın" to listOf("shop=bakery"),
        "banka" to listOf("amenity=bank"),
        "atm" to listOf("amenity=atm"),
        "postane" to listOf("amenity=post_office"),
        "kargo" to listOf("amenity=post_office", "shop=courier"),
        "hastane" to listOf("amenity=hospital", "amenity=clinic"),
        "kırtasiye" to listOf("shop=stationery"),
        "kitapçı" to listOf("shop=books"),
        "benzinlik" to listOf("amenity=fuel"),
        "kafe" to listOf("amenity=cafe"),
        "restoran" to listOf("amenity=restaurant", "amenity=fast_food"),
        "kuaför" to listOf("shop=hairdresser"),
        "spor salonu" to listOf("leisure=fitness_centre"),
        "kütüphane" to listOf("amenity=library"),
        "kasap" to listOf("shop=butcher"),
        "manav" to listOf("shop=greengrocer"),
        "terzi" to listOf("shop=tailor"),
        "cami" to listOf("amenity=place_of_worship"),
        "durak" to listOf("highway=bus_stop"),
        "metro" to listOf("station=subway"),
        "otopark" to listOf("amenity=parking"),
        "park" to listOf("leisure=park"),
        "avm" to listOf("shop=mall"),
        "pazar" to listOf("amenity=marketplace"),
    )

    private val OVERPASS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.osm.jp/api/interpreter",
    )

    fun supports(type: String?): Boolean = type != null && osmTags.containsKey(type)

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private const val UA = "KonumluHatirlatici/1.1 (ESOGU mobil programlama ders projesi)"

    /** Tek tür için (hatırlatma oluştururken kullanılır). Hata durumunda istisna fırlatır. */
    suspend fun nearby(type: String, lat: Double, lng: Double, radiusM: Int = 2000, limit: Int = 8): List<Candidate> {
        val r = search(null, listOf(type), lat, lng, radiusM)
        if (r.items.isEmpty() && r.error != null) error(r.error)
        return r.items.take(limit)
    }

    /** Birden çok tür; önbellek için context verilebilir. Asla istisna fırlatmaz. */
    suspend fun search(context: Context?, types: List<String>, lat: Double, lng: Double, radiusM: Int = 1500): Result =
        withContext(Dispatchers.IO) {
            val valid = types.filter { supports(it) }
            if (valid.isEmpty()) return@withContext Result(emptyList(), "—", "Desteklenen yer türü seçilmedi")
            val cacheKey = "${round2(lat)}_${round2(lng)}_${radiusM}_${valid.sorted().joinToString("-")}"

            val errors = mutableListOf<String>()
            for (url in OVERPASS) {
                try {
                    val items = overpass(url, valid, lat, lng, radiusM)
                    context?.let { saveCache(it, cacheKey, items) }
                    return@withContext Result(items, "OpenStreetMap (${url.toHttpUrl().host})")
                } catch (e: Exception) {
                    errors += "${url.toHttpUrl().host}: ${e.message}"
                    Log.w("PlaceFinder", "Overpass başarısız: $url", e)
                }
            }
            try {
                val items = photon(valid, lat, lng, radiusM)
                if (items.isNotEmpty()) {
                    context?.let { saveCache(it, cacheKey, items) }
                    return@withContext Result(items, "Photon (yedek)")
                }
            } catch (e: Exception) {
                errors += "photon: ${e.message}"
            }
            context?.let { loadCache(it, cacheKey) }?.let { cached ->
                val fresh = cached.map { it.copy(distanceM = LocationHelper.distanceM(lat, lng, it.lat, it.lng)) }
                return@withContext Result(fresh, "Önbellek (çevrimdışı)", errors.joinToString("; "))
            }
            Result(emptyList(), "—", "Yer sunucularına ulaşılamadı. " + errors.joinToString("; ").take(200))
        }

    // ------------------------------------------------------------ Overpass

    private fun overpass(url: String, types: List<String>, lat: Double, lng: Double, radiusM: Int): List<Candidate> {
        val rLat = round3(lat)
        val rLng = round3(lng)
        val tagSet = types.flatMap { osmTags.getValue(it) }.distinct()
        val parts = tagSet.joinToString("") { t ->
            val (k, v) = t.split("=")
            "nwr[\"$k\"=\"$v\"](around:$radiusM,$rLat,$rLng);"
        }
        val query = "[out:json][timeout:15];($parts);out center tags 150;"
        val req = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .post(FormBody.Builder().add("data", query).build())
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            if (!text.trimStart().startsWith("{")) error("JSON olmayan yanıt (sunucu yoğun)")
            val root = JsonParser.parseString(text).asJsonObject
            return root.getAsJsonArray("elements").mapNotNull { el ->
                val o = el.asJsonObject
                val (pLat, pLng) = when {
                    o.has("lat") -> o["lat"].asDouble to o["lon"].asDouble
                    o.has("center") -> o["center"].asJsonObject.let { it["lat"].asDouble to it["lon"].asDouble }
                    else -> return@mapNotNull null
                }
                val tags = o.getAsJsonObject("tags") ?: JsonObject()
                val type = typeOf(tags, types) ?: return@mapNotNull null
                val name = tags.str("name") ?: tags.str("brand") ?: tags.str("operator")
                    ?: type.replaceFirstChar { it.uppercase() }
                Candidate(name, pLat, pLng, LocationHelper.distanceM(lat, lng, pLat, pLng), type)
            }.dedupe()
        }
    }

    private fun typeOf(tags: JsonObject, types: List<String>): String? =
        types.firstOrNull { t ->
            osmTags.getValue(t).any { kv -> val (k, v) = kv.split("="); tags.str(k) == v }
        }

    private fun JsonObject.str(k: String): String? =
        if (has(k) && get(k).isJsonPrimitive) get(k).asString.takeIf { it.isNotBlank() } else null

    // ------------------------------------------------------------ Photon yedeği

    private fun photon(types: List<String>, lat: Double, lng: Double, radiusM: Int): List<Candidate> {
        val out = mutableListOf<Candidate>()
        for (t in types) {
            val b = "https://photon.komoot.io/reverse".toHttpUrl().newBuilder()
                .addQueryParameter("lat", round3(lat).toString())
                .addQueryParameter("lon", round3(lng).toString())
                .addQueryParameter("radius", (radiusM / 1000.0).toString())
                .addQueryParameter("limit", "40")
            osmTags.getValue(t).forEach { b.addQueryParameter("osm_tag", it.replace('=', ':')) }
            val req = Request.Builder().url(b.build()).header("User-Agent", UA).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                root.getAsJsonArray("features")?.forEach { f ->
                    val fo = f.asJsonObject
                    val c = fo.getAsJsonObject("geometry").getAsJsonArray("coordinates")
                    val pLng = c[0].asDouble
                    val pLat = c[1].asDouble
                    val props = fo.getAsJsonObject("properties")
                    val name = props.str("name") ?: t.replaceFirstChar { it.uppercase() }
                    val d = LocationHelper.distanceM(lat, lng, pLat, pLng)
                    if (d <= radiusM) out += Candidate(name, pLat, pLng, d, t)
                }
            }
        }
        return out.dedupe()
    }

    // ------------------------------------------------------------ önbellek

    private val gson = Gson()

    private fun cacheFile(context: Context) = File(context.filesDir, "yer_onbellek.json")

    private fun readAll(context: Context): MutableMap<String, CacheEntry> = runCatching {
        val type = object : TypeToken<MutableMap<String, CacheEntry>>() {}.type
        gson.fromJson<MutableMap<String, CacheEntry>>(cacheFile(context).readText(), type)
    }.getOrNull() ?: mutableMapOf()

    private data class CacheEntry(val time: Long, val items: List<Candidate>)

    @Synchronized
    private fun saveCache(context: Context, key: String, items: List<Candidate>) {
        if (items.isEmpty()) return
        val all = readAll(context)
        all[key] = CacheEntry(System.currentTimeMillis(), items)
        // En yeni 30 bölge kalsın
        val trimmed = all.entries.sortedByDescending { it.value.time }.take(30).associate { it.key to it.value }
        runCatching { cacheFile(context).writeText(gson.toJson(trimmed)) }
    }

    private fun loadCache(context: Context, key: String): List<Candidate>? {
        val e = readAll(context)[key] ?: return null
        return if (System.currentTimeMillis() - e.time < 7L * 24 * 3600_000) e.items else null
    }

    private fun List<Candidate>.dedupe() =
        sortedBy { it.distanceM }.distinctBy { "${it.name}-${(it.lat * 1e4).roundToLong()}-${(it.lng * 1e4).roundToLong()}" }

    private fun round3(v: Double) = Math.round(v * 1000.0) / 1000.0
    private fun round2(v: Double) = Math.round(v * 100.0) / 100.0
}
