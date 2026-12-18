package tr.ycy.konumluhatirlatici.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Kullanıcının kayıtlı yeri (Ev, İş, "Okulun yanındaki market" ...). Koordinatlar yalnızca cihazda. */
@Entity(tableName = "places")
data class Place(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** EVREN'in yer_turu alanıyla eşleşir: market, eczane, ev, is, okul ... */
    val type: String,
    val lat: Double,
    val lng: Double,
    val radiusM: Float = 120f,
    val isHome: Boolean = false,
)

/** Bir hatırlatma. Bir veya birden çok hedef noktaya (ReminderTarget) bağlıdır. */
@Entity(tableName = "reminders")
data class Reminder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Kullanıcının yazdığı özgün cümle (elle oluşturulduysa boş). */
    val sourceText: String = "",
    val task: String,
    val placeType: String?,
    val placeName: String?,
    /** "pazartesi" ... "pazar" veya null (her gün). */
    val day: String?,
    /** "giris" veya "cikis". */
    val trigger: String = TRIGGER_ENTER,
    val recurring: Boolean = false,
    val active: Boolean = true,
    val createdByAi: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastFiredAt: Long = 0,
) {
    companion object {
        const val TRIGGER_ENTER = "giris"
        const val TRIGGER_EXIT = "cikis"
    }
}

@Entity(
    tableName = "reminder_targets",
    foreignKeys = [ForeignKey(
        entity = Reminder::class,
        parentColumns = ["id"],
        childColumns = ["reminderId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("reminderId")],
)
data class ReminderTarget(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val reminderId: Long,
    val name: String,
    val lat: Double,
    val lng: Double,
    val radiusM: Float = 120f,
)

/** Tetiklenme geçmişi: akıllı öneriler bu tablodan özetlenir. */
@Entity(tableName = "trigger_log")
data class TriggerLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val reminderId: Long?,
    val task: String,
    val placeName: String,
    val placeType: String?,
    /** 1 = Pazartesi ... 7 = Pazar */
    val weekday: Int,
    val hour: Int,
    val kind: String,
    val timestamp: Long = System.currentTimeMillis(),
)

data class ReminderWithTargets(
    @androidx.room.Embedded val reminder: Reminder,
    @androidx.room.Relation(parentColumn = "id", entityColumn = "reminderId")
    val targets: List<ReminderTarget>,
)
