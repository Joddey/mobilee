package tr.ycy.konumluhatirlatici.notify

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import tr.ycy.konumluhatirlatici.sensors.AlertMode
import tr.ycy.konumluhatirlatici.sensors.SensorReading

/** Demo ekranının canlı olay akışı (sunumda ne olduğunu göstermek için). */
sealed class AlertEvent(val time: Long = System.currentTimeMillis()) {
    data class Fired(val task: String, val place: String, val mode: AlertMode, val reading: SensorReading?, val source: String) : AlertEvent()
    data class Skipped(val task: String, val reason: String) : AlertEvent()
    data class HomeExit(val mode: AlertMode) : AlertEvent()
    data class Snoozed(val reminderId: Long, val delayMs: Long) : AlertEvent()
}

object AlertEvents {
    private val _flow = MutableSharedFlow<AlertEvent>(replay = 10, extraBufferCapacity = 10)
    val flow: SharedFlow<AlertEvent> = _flow
    fun emit(e: AlertEvent) { _flow.tryEmit(e) }
}
