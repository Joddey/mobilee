package tr.ycy.konumluhatirlatici.data

import android.content.Context
import androidx.core.content.edit

/** Küçük ayarlar: kontrol listesi, demo modu, son algılanan ortam. */
class Settings(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("ayarlar", Context.MODE_PRIVATE)

    var checklist: List<String>
        get() = sp.getString("checklist", null)?.split("\n")?.filter { it.isNotBlank() }
            ?: listOf("Anahtar", "Cüzdan", "Şarj aleti")
        set(v) = sp.edit { putString("checklist", v.joinToString("\n")) }

    var homeExitEnabled: Boolean
        get() = sp.getBoolean("homeExit", true)
        set(v) = sp.edit { putBoolean("homeExit", v) }

    var demoMode: Boolean
        get() = sp.getBoolean("demo", false)
        set(v) = sp.edit { putBoolean("demo", v) }

    /** Ertelenen bildirim tekrar gösterilirken sensör ölçümü yapılamaz; son kip kullanılır. */
    var lastAlertMode: String
        get() = sp.getString("lastMode", "NORMAL") ?: "NORMAL"
        set(v) = sp.edit { putString("lastMode", v) }

    var onboardingDone: Boolean
        get() = sp.getBoolean("onboarding", false)
        set(v) = sp.edit { putBoolean("onboarding", v) }

    /** Haritada ve market alarmında takip edilen yer türleri. */
    var trackTypes: Set<String>
        get() = sp.getStringSet("trackTypes", null) ?: setOf("market")
        set(v) = sp.edit { putStringSet("trackTypes", v) }

    var trackingEnabled: Boolean
        get() = sp.getBoolean("tracking", false)
        set(v) = sp.edit { putBoolean("tracking", v) }

    /** Bir yerin bu kadar yakınından geçilince alarm çalar (metre). */
    var alarmRadiusM: Float
        get() = sp.getFloat("alarmRadius", 60f)
        set(v) = sp.edit { putFloat("alarmRadius", v) }

    /** Açıksa yalnızca o türde aktif bir hatırlatma varken alarm çalar. */
    var alarmOnlyWithReminder: Boolean
        get() = sp.getBoolean("onlyWithReminder", false)
        set(v) = sp.edit { putBoolean("onlyWithReminder", v) }

    // ---------------------------------------------------------------- dil modeli
    /** "proxy" = EVREN ara sunucusu, "direct" = OpenAI uyumlu API'ye doğrudan */
    var llmMode: String
        get() = sp.getString("llmMode", "proxy") ?: "proxy"
        set(v) = sp.edit { putString("llmMode", v) }

    var proxyUrl: String
        get() = sp.getString("proxyUrl", null) ?: tr.ycy.konumluhatirlatici.BuildConfig.EVREN_PROXY_URL
        set(v) = sp.edit { putString("proxyUrl", v.trim()) }

    var appToken: String
        get() = sp.getString("appToken", null) ?: tr.ycy.konumluhatirlatici.BuildConfig.EVREN_APP_TOKEN
        set(v) = sp.edit { putString("appToken", v.trim()) }

    var llmBaseUrl: String
        get() = sp.getString("llmBaseUrl", "") ?: ""
        set(v) = sp.edit { putString("llmBaseUrl", v.trim()) }

    /** Kullanıcının girdiği anahtar: APK'da değil, yalnızca bu cihazın uygulama verisinde. */
    var llmApiKey: String
        get() = sp.getString("llmApiKey", "") ?: ""
        set(v) = sp.edit { putString("llmApiKey", v.trim()) }

    var llmModel: String
        get() = sp.getString("llmModel", "") ?: ""
        set(v) = sp.edit { putString("llmModel", v.trim()) }

    // ---------------------------------------------------------------- algılama yöntemleri
    var monitorGps: Boolean
        get() = sp.getBoolean("monGps", false)
        set(v) = sp.edit { putBoolean("monGps", v) }

    var monitorWifi: Boolean
        get() = sp.getBoolean("monWifi", false)
        set(v) = sp.edit { putBoolean("monWifi", v) }

    var monitorCell: Boolean
        get() = sp.getBoolean("monCell", false)
        set(v) = sp.edit { putBoolean("monCell", v) }

    /** Evden çıkış alarmını hangi yöntem çaldırır: gps, wifi, baz, ilk (ilk algılayan) */
    var homeExitMethod: String
        get() = sp.getString("homeExitMethod", "ilk") ?: "ilk"
        set(v) = sp.edit { putString("homeExitMethod", v) }

    /** İsteğe bağlı: baz istasyonundan koordinat tahmini için OpenCellID anahtarı. */
    var openCellIdKey: String
        get() = sp.getString("ocidKey", "") ?: ""
        set(v) = sp.edit { putString("ocidKey", v.trim()) }

    fun anyMonitorOn() = trackingEnabled || monitorGps || monitorWifi || monitorCell

    /** Akıllı önerilerde reddedilenler tekrar gösterilmesin. */
    var dismissedSuggestions: Set<String>
        get() = sp.getStringSet("dismissed", emptySet()) ?: emptySet()
        set(v) = sp.edit { putStringSet("dismissed", v) }
}
