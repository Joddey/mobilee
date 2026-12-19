package tr.ycy.konumluhatirlatici.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Place
import tr.ycy.konumluhatirlatici.data.ReminderRepository
import tr.ycy.konumluhatirlatici.data.ReminderWithTargets
import tr.ycy.konumluhatirlatici.data.Settings
import tr.ycy.konumluhatirlatici.data.TriggerLog
import tr.ycy.konumluhatirlatici.evren.Suggestion
import tr.ycy.konumluhatirlatici.evren.SuggestionEngine

class MainViewModel(app: Application) : AndroidViewModel(app) {

    val repo = ReminderRepository(app)
    private val settings = Settings(app)

    val reminders: StateFlow<List<ReminderWithTargets>> =
        repo.reminders.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val places: StateFlow<List<Place>> =
        repo.places.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val logs: StateFlow<List<TriggerLog>> =
        repo.logs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val suggestions = MutableStateFlow<List<Suggestion>>(emptyList())
    val suggestionStatus = MutableStateFlow<String?>(null)

    fun loadSuggestions() = viewModelScope.launch {
        suggestionStatus.value = "EVREN alışkanlıklarını inceliyor…"
        SuggestionEngine(getApplication<Application>()).fetch()
            .onSuccess { r ->
                val dismissed = settings.dismissedSuggestions
                suggestions.value = r.suggestions.filter { key(it) !in dismissed }
                suggestionStatus.value = if (suggestions.value.isEmpty()) "Henüz tekrarlayan bir alışkanlık yok." else null
            }
            .onFailure { suggestionStatus.value = "Öneriler alınamadı: " + tr.ycy.konumluhatirlatici.evren.EvrenClient.friendlyError(it) }
    }

    fun dismiss(s: Suggestion) {
        settings.dismissedSuggestions = settings.dismissedSuggestions + key(s)
        suggestions.value = suggestions.value - s
    }

    private fun key(s: Suggestion) = "${s.gorev}|${s.gun}|${s.yerTuru}"

    fun setActive(id: Long, active: Boolean) = viewModelScope.launch { repo.setActive(id, active) }
    fun delete(id: Long) = viewModelScope.launch { repo.delete(id) }
    fun deletePlace(p: Place) = viewModelScope.launch { repo.deletePlace(p) }
    fun setHome(p: Place) = viewModelScope.launch { repo.setHome(p) }
    fun addPlace(name: String, type: String, lat: Double, lng: Double, radius: Float, home: Boolean) =
        viewModelScope.launch { repo.addPlace(name, type, lat, lng, radius, home) }
}
