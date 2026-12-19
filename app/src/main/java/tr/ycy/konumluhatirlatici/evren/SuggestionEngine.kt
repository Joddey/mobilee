package tr.ycy.konumluhatirlatici.evren

import tr.ycy.konumluhatirlatici.data.AppDatabase
import tr.ycy.konumluhatirlatici.data.Days

/**
 * Akıllı öneriler: tetiklenme geçmişi cihazda özetlenir (görev + yer adı + gün + sayı).
 * EVREN'e koordinat ya da ham geçmiş değil, yalnızca bu özet gider.
 */
class SuggestionEngine(private val context: android.content.Context) {

    private val db = AppDatabase.get(context)

    suspend fun buildHistory(): List<HistoryItem> {
        val logs = db.logs().recent(300).filter { it.reminderId != null }
        return logs.groupBy { Triple(it.task, it.placeName, it.weekday) }
            .map { (k, v) ->
                HistoryItem(
                    task = k.first, place = k.second, placeType = v.first().placeType,
                    weekday = Days.names[k.third - 1], count = v.size,
                )
            }
            .sortedByDescending { it.count }
            .take(20)
    }

    suspend fun fetch(): Result<SuggestResponse> = runCatching {
        val history = buildHistory()
        if (history.none { it.count >= 2 }) return@runCatching SuggestResponse("{}", emptyList(), false)
        val existing = db.reminders().activeWithTargets()
            .filter { it.reminder.recurring }
            .map { "${it.reminder.task} (${it.reminder.day ?: "her gün"})" }
        EvrenClient.suggest(context, SuggestRequest(history, existing))
    }
}
