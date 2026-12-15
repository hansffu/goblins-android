package io.github.hansffu.goblins.persistence

import androidx.room.*
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Entity
internal data class WaitRecord(
    @PrimaryKey val key: String, val entry: String, val thread: Boolean,
    val stretch: String = UUID.randomUUID().toString(),
    val lastAnswer: String? = null, val changed: Long = 0,
    val alerted: Boolean = false, val dismissed: Boolean = false, val removed: Boolean = false,
)

@Entity
internal data class ShadeDraft(@PrimaryKey val token: String, val entry: String, val instance: String,
    val goblin: String, val thread: String, val body: String, val parent: String?)

@Dao
internal interface NotificationDao {
    @Query("SELECT * FROM WaitRecord") fun records(): List<WaitRecord>
    @Upsert fun put(record: WaitRecord)
    @Delete fun remove(record: WaitRecord)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun keep(draft: ShadeDraft)
    @Query("SELECT * FROM ShadeDraft WHERE entry=:entry AND instance=:instance AND goblin=:goblin AND thread=:thread")
    fun drafts(entry: String, instance: String, goblin: String, thread: String): Flow<List<ShadeDraft>>
    @Delete suspend fun discard(draft: ShadeDraft)
    @Query("DELETE FROM ShadeDraft WHERE entry NOT IN (:entries)") fun prune(entries: List<String>)
}

@Database(entities = [WaitRecord::class, ShadeDraft::class], version = 1, exportSchema = false)
internal abstract class NotificationDatabase : RoomDatabase() {
    abstract fun notifications(): NotificationDao
}
