package tr.ycy.konumluhatirlatici.location

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

/**
 * Kayıtlı yerlerde eşleşme yoksa yakındaki uygun noktaları OpenStreetMap'ten (Overpass API) bulur.
 * Anahtar gerektirmez. Gizlilik: konum ~100 m'ye yuvarlanarak gönderilir; EVREN'e hiç koordinat gitmez.
 */
object PlaceFinder {

    data class Candidate(val name: String, val lat: Double, val lng: Double, val distanceM: Float)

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
        "durak" to listOf("highway=bus_stop", "public_transport=platform"),
        "metro" to listOf("railway=station", "station=subway"),
        "otopark" to listOf("amenity=parking"),
        "park" to listOf("leisure=park"),
        "avm" to listOf("shop=mall"),
        "pazar" to listOf("amenity=marketplace"),
    )

    fun supports(type: String?): Boolean = type != null && osmTags.containsKey(type)

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun nearby(type: String, lat: Double, lng: Double, radiusM: Int = 2000, limit: Int = 8): List<Candidate> =
        withContext(Dispatchers.IO) {
            val tags = osmTags[type] ?: return@withContext emptyList()
            val rLat = round3(lat)
            val rLng = round3(lng)
            val parts = tags.joinToString("") { t ->
                val (k, v) = t.split("=")
                "nwr[\"$k\"=\"$v\"](around:$radiusM,$rLat,$rLng);"
            }
            val query = "[out:json][timeout:20];($parts);out center 40;"
            val body = FormBody.Builder().add("data", query).build()
            val req = Request.Builder()
                .url("https://overpass-api.de/api/interpreter")
                .header("User-Agent", "KonumluHatirlatici/1.0 (ders projesi)")
                .post(body).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Yer araması başarısız (HTTP ${resp.code})")
                val root = JsonParser.parseString(resp.body!!.string()).asJsonObject
                root.getAsJsonArray("elements").mapNotNull { el ->
                    val o = el.asJsonObject
                    val (pLat, pLng) = when {
                        o.has("lat") -> o["lat"].asDouble to o["lon"].asDouble
                        o.has("center") -> o["center"].asJsonObject.let { it["lat"].asDouble to it["lon"].asDouble }
                        else -> return@mapNotNull null
                    }
                    val tagsObj = o.getAsJsonObject("tags")
                    val name = tagsObj?.get("name")?.asString
                        ?: tagsObj?.get("brand")?.asString
                        ?: type.replaceFirstChar { it.uppercase() }
                    Candidate(name, pLat, pLng, LocationHelper.distanceM(lat, lng, pLat, pLng))
                }.sortedBy { it.distanceM }.distinctBy { "${it.name}-${(it.lat * 1e4).roundToLong()}" }.take(limit)
            }
        }

    private fun round3(v: Double) = Math.round(v * 1000.0) / 1000.0
}
