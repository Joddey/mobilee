package tr.ycy.konumluhatirlatici.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaceDao {
    @Query("SELECT * FROM places ORDER BY isHome DESC, name")
    fun observeAll(): Flow<List<Place>>

    @Query("SELECT * FROM places")
    suspend fun all(): List<Place>

    @Query("SELECT * FROM places WHERE id = :id")
    suspend fun byId(id: Long): Place?

    @Query("SELECT * FROM places WHERE isHome = 1 LIMIT 1")
    suspend fun home(): Place?

    @Query("UPDATE places SET isHome = 0")
    suspend fun clearHome()

    @Insert
    suspend fun insert(p: Place): Long

    @Update
    suspend fun update(p: Place)

    @Delete
    suspend fun delete(p: Place)
}

@Dao
interface ReminderDao {
    @Transaction
    @Query("SELECT * FROM reminders ORDER BY active DESC, createdAt DESC")
    fun observeAll(): Flow<List<ReminderWithTargets>>

    @Transaction
    @Query("SELECT * FROM reminders WHERE active = 1")
    suspend fun activeWithTargets(): List<ReminderWithTargets>

    @Transaction
    @Query("SELECT * FROM reminders WHERE id = :id")
    suspend fun withTargets(id: Long): ReminderWithTargets?

    @Query("SELECT * FROM reminder_targets WHERE id = :id")
    suspend fun target(id: Long): ReminderTarget?

    @Insert
    suspend fun insert(r: Reminder): Long

    @Insert
    suspend fun insertTargets(t: List<ReminderTarget>): List<Long>

    @Update
    suspend fun update(r: Reminder)

    @Query("UPDATE reminders SET active = :active WHERE id = :id")
    suspend fun setActive(id: Long, active: Boolean)

    @Query("UPDATE reminders SET lastFiredAt = :ts WHERE id = :id")
    suspend fun markFired(id: Long, ts: Long)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface LogDao {
    @Insert
    suspend fun insert(l: TriggerLog)

    @Query("SELECT * FROM trigger_log ORDER BY timestamp DESC LIMIT :limit")
    suspend fun recent(limit: Int = 200): List<TriggerLog>

    @Query("SELECT * FROM trigger_log ORDER BY timestamp DESC LIMIT 30")
    fun observeRecent(): Flow<List<TriggerLog>>
}
