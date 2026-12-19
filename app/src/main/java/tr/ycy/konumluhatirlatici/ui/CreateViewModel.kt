package tr.ycy.konumluhatirlatici.ui

import android.Manifest
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.data.Days
import tr.ycy.konumluhatirlatici.data.Place
import tr.ycy.konumluhatirlatici.data.ReminderRepository
import tr.ycy.konumluhatirlatici.data.TargetSpec
import tr.ycy.konumluhatirlatici.evren.EvrenClient
import tr.ycy.konumluhatirlatici.evren.ParseRequest
import tr.ycy.konumluhatirlatici.evren.ParsedReminder
import tr.ycy.konumluhatirlatici.evren.ReminderValidator
import tr.ycy.konumluhatirlatici.evren.ValidReminder
import tr.ycy.konumluhatirlatici.location.LocationHelper
import tr.ycy.konumluhatirlatici.location.MockLocationController
import tr.ycy.konumluhatirlatici.ui.screens.has

data class CreateState(
    val text: String = "",
    val loading: Boolean = false,
    val rawJson: String? = null,
    val mockAi: Boolean = false,
    val valid: ValidReminder? = null,
    val note: String? = null,
    val candidates: List<TargetSpec> = emptyList(),
    val selected: Set<Int> = emptySet(),
    val error: String? = null,
    val saved: Boolean = false,
    val savedWarning: String? = null,
    val manual: Boolean = false,
)

class CreateViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = ReminderRepository(app)
    val state = MutableStateFlow(CreateState())

    fun setText(t: String) = state.update { it.copy(text = t, error = null) }
    fun setManual(m: Boolean) = state.update { it.copy(manual = m, error = null) }

    /** 1) Cümleyi EVREN'e gönder  2) JSON'u doğrula  3) Yeri koordinata çevir */
    fun parseWithEvren() {
        val text = state.value.text.trim()
        if (text.length < 3) { state.update { it.copy(error = "Bir cümle yaz.") }; return }
        state.update { CreateState(text = text, loading = true) }
        viewModelScope.launch {
            try {
                val resp = EvrenClient.parse(getApplication<Application>(), ParseRequest(text, Days.todayName(), repo.savedPlaceNames()))
                state.update { it.copy(rawJson = resp.raw, mockAi = resp.mock) }
                applyParsed(resp.result, byAi = true)
            } catch (e: Exception) {
                // Yapay zekâ yoksa uygulama yine çalışır: form açılır.
                state.update { it.copy(loading = false, error = EvrenClient.friendlyError(e), manual = true) }
            }
        }
    }

    /** Öneri kartından gelen hazır JSON (EVREN'e tekrar sormaya gerek yok). */
    fun prefill(json: String) {
        val p = runCatching { Gson().fromJson(json, ParsedReminder::class.java) }.getOrNull() ?: return
        state.update { CreateState(text = p.gorev ?: "", loading = true, rawJson = json) }
        viewModelScope.launch { applyParsed(p, byAi = true) }
    }

    private suspend fun applyParsed(p: ParsedReminder, byAi: Boolean) {
        val v = ReminderValidator.validate(p).getOrElse { e ->
            state.update { it.copy(loading = false, error = "Doğrulama: ${e.message}. Elle düzeltebilirsin.", manual = true) }
            return
        }
        val here = currentLatLng()
        val res = repo.resolve(v, here)
        state.update {
            it.copy(
                loading = false, valid = v, note = res.note, candidates = res.candidates,
                selected = res.candidates.indices.take(8).toSet(),
            )
        }
    }

    /** Elle oluşturma (yapay zekâ olmadan): aynı doğrulama ve yer çözümleme yolundan geçer. */
    fun manualSubmit(task: String, type: String, day: String?, trigger: String, recurring: Boolean) {
        state.update { it.copy(loading = true, error = null, rawJson = null) }
        viewModelScope.launch {
            applyParsed(ParsedReminder(task, type, null, day, trigger, recurring), byAi = false)
        }
    }

    fun toggle(i: Int) = state.update {
        it.copy(selected = if (i in it.selected) it.selected - i else it.selected + i)
    }

    /** Eşleşme yoksa: kayıtlı bir yer ya da anlık konum hedef olarak eklenir. */
    fun addCandidate(t: TargetSpec) = state.update {
        val list = it.candidates + t
        it.copy(candidates = list, selected = it.selected + (list.size - 1))
    }

    fun addCurrentLocation() = viewModelScope.launch {
        val h = currentLatLng() ?: run { state.update { it.copy(error = "Konum alınamadı.") }; return@launch }
        addCandidate(TargetSpec("Şu anki konum", h.first, h.second, 100f, "anlik", 0f))
    }

    fun addSaved(p: Place) = addCandidate(TargetSpec(p.name, p.lat, p.lng, p.radiusM, "kayitli"))

    fun updateValid(v: ValidReminder) = state.update { it.copy(valid = v) }

    fun save() {
        val s = state.value
        val v = s.valid ?: return
        val targets = s.selected.sorted().mapNotNull { s.candidates.getOrNull(it) }
        if (targets.isEmpty()) { state.update { it.copy(error = "En az bir hedef yer seç.") }; return }
        viewModelScope.launch {
            val (_, ok) = repo.create(v, s.text, targets, byAi = s.rawJson != null)
            state.update {
                it.copy(saved = true, savedWarning = if (ok) null else
                    "Hatırlatma kaydedildi ama bölge kurulamadı. Arka plan konum iznini ve konum servislerini kontrol et.")
            }
        }
    }

    private suspend fun currentLatLng(): Pair<Double, Double>? {
        MockLocationController.position.value?.let { return it.latitude to it.longitude }
        val ctx = getApplication<Application>()
        if (!ctx.has(Manifest.permission.ACCESS_FINE_LOCATION)) return null
        return LocationHelper.current(ctx)?.let { it.latitude to it.longitude }
    }
}
