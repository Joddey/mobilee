package tr.ycy.konumluhatirlatici.evren

import com.google.gson.annotations.SerializedName
import okhttp3.OkHttpClient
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

object EvrenClient {

    val api: EvrenApi by lazy {
        val http = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder()
                    .header("X-App-Token", BuildConfig.EVREN_APP_TOKEN).build())
            }
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
            })
            .build()
        val base = BuildConfig.EVREN_PROXY_URL.let { if (it.endsWith("/")) it else "$it/" }
        Retrofit.Builder().baseUrl(base).client(http)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(EvrenApi::class.java)
    }

    /** Kullanıcıya gösterilecek anlaşılır hata metni. */
    fun friendlyError(e: Throwable): String = when (e) {
        is IOException -> "EVREN'e ulaşılamadı (internet veya proxy kapalı). Hatırlatmayı elle oluşturabilirsin."
        is HttpException -> when (e.code()) {
            401 -> "Proxy jetonu hatalı (EVREN_APP_TOKEN)."
            422 -> "EVREN cümleyi anlayamadı. Biraz daha açık yazmayı dene ya da elle oluştur."
            429 -> "Çok fazla istek. Birkaç saniye sonra tekrar dene."
            else -> "EVREN hata döndürdü (HTTP ${e.code()}). Elle oluşturabilirsin."
        }
        else -> e.message ?: "Bilinmeyen hata"
    }
}
