package tr.ycy.konumluhatirlatici.evren

import com.google.gson.annotations.SerializedName
import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import tr.ycy.konumluhatirlatici.BuildConfig
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Reminder
import tr.ycy.konumluhatirlatici.data.Settings
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

// ------------------------------------------------------------ istek / yanıt modelleri

data class ParseRequest(
    val text: String,
    val today: String,
    @SerializedName("saved_places") val savedPlaces: List<String>,
)

/** EVREN'in döndürdüğü yapılandırılmış hatırlatma (proxy de doğrular, uygulama tekrar doğrular). */
data class ParsedReminder(
    val gorev: String?,
    @SerializedName("yer_turu") val yerTuru: String?,
    @SerializedName("yer_adi") val yerAdi: String?,
    val gun: String?,
    val tetikleme: String?,
    val tekrar: Boolean?,
)

data class ParseResponse(val raw: String, val result: ParsedReminder, val mock: Boolean)

data class HistoryItem(
    val task: String,
    val place: String,
    @SerializedName("place_type") val placeType: String?,
    val weekday: String,
    val count: Int,
)

data class SuggestRequest(val history: List<HistoryItem>, val existing: List<String>)

data class Suggestion(
    val metin: String,
    val gorev: String,
    @SerializedName("yer_turu") val yerTuru: String?,
    @SerializedName("yer_adi") val yerAdi: String?,
    val gun: String?,
    val tetikleme: String?,
    val tekrar: Boolean?,
) {
    fun asParsed() = ParsedReminder(gorev, yerTuru, yerAdi, gun, tetikleme, tekrar)
}

data class SuggestResponse(val raw: String, val suggestions: List<Suggestion>, val mock: Boolean)

data class Health(val ok: Boolean, val mock: Boolean, val model: String?)

interface EvrenApi {
    @POST("parse") suspend fun parse(@Body body: ParseRequest): ParseResponse
    @POST("suggest") suspend fun suggest(@Body body: SuggestRequest): SuggestResponse
    @GET("health") suspend fun health(): Health
}

// ------------------------------------------------------------ doğrulanmış sonuç

data class ValidReminder(
    val task: String,
    val placeType: String?,
    val placeName: String?,
    val day: String?,
    val trigger: String,
    val recurring: Boolean,
)

object ReminderValidator {
    private val tr = Locale.forLanguageTag("tr")

    /**
     * Yapay zekâ çıktısına körü körüne güvenilmez: alanlar temizlenir, tanınmayan değerler
     * güvenli varsayılana çekilir, görev boşsa hata verilir.
     */
    fun validate(p: ParsedReminder): Result<ValidReminder> {
        val task = p.gorev?.trim()?.take(160)
        if (task.isNullOrBlank()) return Result.failure(IllegalArgumentException("Görev anlaşılamadı"))
        val trigger = when (p.tetikleme?.trim()?.lowercase(tr)) {
            "cikis", "çıkış", "cıkış" -> Reminder.TRIGGER_EXIT
            else -> Reminder.TRIGGER_ENTER
        }
        val type = p.yerTuru?.trim()?.lowercase(tr)?.takeIf { it.isNotBlank() && it != "null" }
        val name = p.yerAdi?.trim()?.takeIf { it.isNotBlank() && it.lowercase(tr) != "null" }
        if (type == null && name == null) return Result.failure(IllegalArgumentException("Yer bilgisi bulunamadı"))
        return Result.success(ValidReminder(
            task = task.replaceFirstChar { it.titlecase(tr) },
            placeType = type,
            placeName = name,
            day = Days.normalize(p.gun),
            trigger = trigger,
            recurring = p.tekrar == true,
        ))
    }
}

// ------------------------------------------------------------ istemci

/** Doğrudan modda API'nin döndürdüğü anlaşılır hata. */
class LlmHttpException(val code: Int, msg: String) : Exception(msg)

/**
 * Dil modeli istemcisi. İki kip (Ayarlar ekranından seçilir):
 *  - proxy  : EVREN ara sunucusu (anahtar sunucuda, uygulamada yok)
 *  - direct : OpenAI uyumlu herhangi bir API'ye doğrudan (EVREN, Groq, OpenRouter, Gemini ...).
 *             Anahtar kullanıcı tarafından girilir, APK'nın içinde yoktur.
 */
object EvrenClient {

    private val gson = Gson()

    private fun http(token: String?): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val b = chain.request().newBuilder()
            if (token != null) b.header("X-App-Token", token)
            chain.proceed(b.build())
        }
        .addInterceptor(HttpLoggingInterceptor().apply {
            // Anahtar loga düşmesin diye yalnızca başlıklar değil gövde de sadece debug'da
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        })
        .build()

    private var cachedProxy: Pair<String, EvrenApi>? = null

    private fun proxyApi(s: Settings): EvrenApi {
        val base = s.proxyUrl.let { if (it.endsWith("/")) it else "$it/" }
        val key = base + "|" + s.appToken
        cachedProxy?.let { if (it.first == key) return it.second }
        val api = Retrofit.Builder().baseUrl(base).client(http(s.appToken))
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(EvrenApi::class.java)
        cachedProxy = key to api
        return api
    }

    fun modeLabel(context: Context): String {
        val s = Settings(context)
        return if (s.llmMode == "direct") "Doğrudan: ${s.llmModel.ifBlank { "model yok" }}" else "EVREN proxy"
    }

    suspend fun parse(context: Context, req: ParseRequest): ParseResponse {
        val s = Settings(context)
        if (s.llmMode != "direct") return proxyApi(s).parse(req)
        val user = "Bugün: ${req.today}. Kayıtlı yerler: ${req.savedPlaces.joinToString().ifBlank { "yok" }}\nCümle: ${req.text}"
        val messages = mutableListOf(msg("system", Prompts.PARSE_SYSTEM))
        Prompts.PARSE_EXAMPLES.forEach { (u, a) -> messages += msg("user", u); messages += msg("assistant", a) }
        messages += msg("user", user)
        val raw = chat(s, messages)
        val obj = extractJson(raw) ?: throw LlmHttpException(422, "Model JSON döndürmedi")
        val parsed = gson.fromJson(obj, ParsedReminder::class.java)
        return ParseResponse(raw, parsed, mock = false)
    }

    suspend fun suggest(context: Context, req: SuggestRequest): SuggestResponse {
        val s = Settings(context)
        if (s.llmMode != "direct") return proxyApi(s).suggest(req)
        val summary = req.history.joinToString("\n") { "- ${it.task} | ${it.place} (${it.placeType ?: "?"}) | ${it.weekday} | ${it.count} kez" }
        val existing = req.existing.joinToString("\n") { "- $it" }.ifBlank { "yok" }
        val raw = chat(s, listOf(
            msg("system", Prompts.SUGGEST_SYSTEM),
            msg("user", "Geçmiş:\n$summary\n\nMevcut hatırlatmalar:\n$existing"),
        ))
        val arr = extractJson(raw)?.getAsJsonArray("oneriler") ?: JsonArray()
        val list = arr.mapNotNull { runCatching { gson.fromJson(it, Suggestion::class.java) }.getOrNull() }
            .filter { !it.metin.isNullOrBlank() && !it.gorev.isNullOrBlank() }
            .take(3)
        return SuggestResponse(raw, list, mock = false)
    }

    /** Ayarlar ekranındaki "Bağlantıyı dene" düğmesi. */
    suspend fun test(context: Context): String {
        val s = Settings(context)
        return if (s.llmMode != "direct") {
            val h = proxyApi(s).health()
            if (h.mock) "Proxy çalışıyor (MOCK modunda, EVREN çağrılmıyor)" else "Proxy çalışıyor, model: ${h.model}"
        } else {
            val r = parse(context, ParseRequest("Markete uğrayınca süt al", Days.todayName(), emptyList()))
            "Model yanıt verdi:\n${r.raw.trim().take(400)}"
        }
    }

    private fun msg(role: String, content: String) = JsonObject().apply {
        addProperty("role", role); addProperty("content", content)
    }

    private suspend fun chat(s: Settings, messages: List<JsonObject>): String = withContext(Dispatchers.IO) {
        if (s.llmBaseUrl.isBlank() || s.llmModel.isBlank())
            throw LlmHttpException(0, "Ayarlar'da API adresi ve model adı girilmemiş")
        val body = JsonObject().apply {
            addProperty("model", s.llmModel)
            addProperty("temperature", 0)
            // EVREN'deki DeepSeek/Qwen/GLM modelleri önce "düşünür"; düşünme ve cevap aynı max_tokens bütçesini
            // paylaşır. Kısa bir JSON için düşünmeyi kapatıp bütçeyi bol tutuyoruz.
            addProperty("max_tokens", 2048)
            if (isEvren(s.llmBaseUrl)) addProperty("thinking", false)
            add("messages", JsonArray().apply { messages.forEach { add(it) } })
        }
        val url = s.llmBaseUrl.trimEnd('/') + "/chat/completions"
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer ${s.llmApiKey}")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http(null).newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw LlmHttpException(resp.code, "HTTP ${resp.code}: ${text.take(200)}")
            runCatching {
                JsonParser.parseString(text).asJsonObject
                    .getAsJsonArray("choices")[0].asJsonObject
                    .getAsJsonObject("message")["content"].asString
            }.getOrElse { throw LlmHttpException(502, "Beklenmeyen yanıt biçimi") }
        }
    }

    fun isEvren(url: String) = url.contains("evren", ignoreCase = true)

    /** Ayarlar'daki "Modelleri getir": /models ucundan sohbet modellerini listeler. */
    suspend fun listModels(context: Context): List<String> = withContext(Dispatchers.IO) {
        val s = Settings(context)
        if (s.llmBaseUrl.isBlank()) throw LlmHttpException(0, "Önce API adresini gir")
        val req = Request.Builder().url(s.llmBaseUrl.trimEnd('/') + "/models")
            .header("Authorization", "Bearer ${s.llmApiKey}").get().build()
        http(null).newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw LlmHttpException(resp.code, "HTTP ${resp.code}: ${text.take(200)}")
            JsonParser.parseString(text).asJsonObject.getAsJsonArray("data").mapNotNull { el ->
                val o = el.asJsonObject
                val task = if (o.has("task") && !o["task"].isJsonNull) o["task"].asString else "chat"
                if (task == "chat") o["id"].asString else null
            }
        }
    }

    /** Model ```json blokları veya açıklama eklese de ilk dengeli { ... } nesnesini çıkarır. */
    fun extractJson(text: String): JsonObject? {
        val t = text.replace("```json", "").replace("```", "")
        val start = t.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until t.length) {
            val c = t[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
            } else when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return runCatching { JsonParser.parseString(t.substring(start, i + 1)).asJsonObject }.getOrNull()
                }
            }
        }
        return null
    }

    /** Kullanıcıya gösterilecek anlaşılır hata metni. */
    fun friendlyError(e: Throwable): String = when (e) {
        is LlmHttpException -> when (e.code) {
            0 -> e.message ?: "Ayarlar eksik"
            401 -> "API anahtarı geçersiz (HTTP 401). Ayarlar'ı kontrol et."
            403 -> if (e.message?.contains("terms") == true)
                "EVREN kullanım şartları onaylanmamış. EVREN panelinde LLM Çıkarım → Test Alanı'ndan tek tıkla onayla."
            else "Yetkisiz (HTTP 403): anahtarın bu modele izni yok ya da şartlar onaylanmamış. ${e.message?.take(120)}"
            402 -> "EVREN kredin yetersiz (HTTP 402)."
            404 -> "API adresi ya da model adı yanlış (HTTP 404)."
            422 -> "Model cümleyi anlayamadı. Biraz daha açık yaz ya da elle oluştur."
            429 -> "Kota/istek sınırı aşıldı (HTTP 429). Biraz sonra dene."
            503 -> "Model şu an yoğun (HTTP 503). Biraz sonra dene ya da model adına auto yaz."
            else -> "Dil modeli hatası: ${e.message}"
        }
        is IOException -> "Dil modeline ulaşılamadı (internet, proxy adresi veya API adresi). Hatırlatmayı elle oluşturabilirsin."
        is HttpException -> when (e.code()) {
            401 -> "Proxy jetonu hatalı. Ayarlar'dan düzelt."
            422 -> "EVREN cümleyi anlayamadı. Biraz daha açık yazmayı dene ya da elle oluştur."
            429 -> "Çok fazla istek. Birkaç saniye sonra tekrar dene."
            else -> "Proxy hata döndürdü (HTTP ${e.code()})."
        }
        else -> e.message ?: "Bilinmeyen hata"
    }
}

/** Proxy'deki istemlerin aynısı: doğrudan kipte uygulama kendisi gönderir. */
object Prompts {
    private val GUNLER = Days.names
    private val TURLER = listOf(
        "market", "eczane", "fırın", "banka", "atm", "postane", "kargo", "hastane", "kırtasiye",
        "kitapçı", "benzinlik", "kafe", "restoran", "kuaför", "spor salonu", "kütüphane", "kasap",
        "manav", "terzi", "cami", "durak", "metro", "otopark", "park", "avm", "pazar",
        "ev", "iş", "okul", "diğer",
    )

    val PARSE_SYSTEM = """Sen bir mobil hatırlatma uygulamasının ayrıştırıcısısın.
Kullanıcının Türkçe cümlesinden YER, ZAMAN ve GÖREV bilgisini çıkar.
YALNIZCA şu JSON nesnesini döndür, başka hiçbir metin yazma:
{"gorev": string, "yer_turu": string|null, "yer_adi": string|null, "gun": string|null, "tetikleme": "giris"|"cikis", "tekrar": boolean}

Kurallar:
- gorev: yapılacak iş, kısa ve emir kipinde ("Süt al", "Annemin ilaçlarını al"). Yer ve gün ifadelerini görevden çıkar.
- yer_turu: şu listeden biri: ${TURLER.joinToString(", ")}. Uymuyorsa "diğer".
- yer_adi: cümlede belirli bir yer adı geçiyorsa o; kullanıcının kayıtlı yerlerinden biriyle eşleşiyorsa kayıtlı adı aynen yaz; yoksa null.
- gun: ${GUNLER.joinToString(", ")} veya null. "yarın" gibi göreli ifadeleri verilen bugünün gününe göre çevir.
- tetikleme: "çıkınca/çıkarken/ayrılınca" -> "cikis"; "varınca/uğrayınca/gidince/gelince" -> "giris".
- tekrar: "her", "her zaman", "her cuma" gibi ifadeler varsa true."""

    val PARSE_EXAMPLES = listOf(
        "Bugün: salı. Kayıtlı yerler: Ev, İş\nCümle: Markete uğrayınca süt al" to
            "{\"gorev\": \"Süt al\", \"yer_turu\": \"market\", \"yer_adi\": null, \"gun\": null, \"tetikleme\": \"giris\", \"tekrar\": false}",
        "Bugün: salı. Kayıtlı yerler: Ev, İş\nCümle: Cuma eczaneye uğrayınca annemin ilaçlarını al" to
            "{\"gorev\": \"Annemin ilaçlarını al\", \"yer_turu\": \"eczane\", \"yer_adi\": null, \"gun\": \"cuma\", \"tetikleme\": \"giris\", \"tekrar\": false}",
        "Bugün: perşembe. Kayıtlı yerler: Ev, İş, Okul\nCümle: Yarın işten çıkarken kargoyu almayı unutma" to
            "{\"gorev\": \"Kargoyu al\", \"yer_turu\": \"iş\", \"yer_adi\": \"İş\", \"gun\": \"cuma\", \"tetikleme\": \"cikis\", \"tekrar\": false}",
    )

    val SUGGEST_SYSTEM = """Sen bir konumlu hatırlatma uygulamasının öneri motorusun.
Kullanıcının hatırlatma geçmişi özetini alırsın (görev, yer, gün, kaç kez).
Tekrarlayan alışkanlıkları bul ve en fazla 3 öneri üret. Zaten var olan hatırlatmaları önerme.
Öneri metni samimi, kısa ve soru biçiminde olsun.
YALNIZCA şu JSON'u döndür:
{"oneriler": [{"metin": string, "gorev": string, "yer_turu": string|null, "yer_adi": string|null, "gun": string|null, "tetikleme": "giris"|"cikis", "tekrar": true}]}
Örüntü yoksa {"oneriler": []} döndür."""
}
