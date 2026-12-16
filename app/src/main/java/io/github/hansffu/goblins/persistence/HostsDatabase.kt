package io.github.hansffu.goblins.persistence

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.hansffu.goblins.domain.*

@Entity(indices = [Index("label", unique = true), Index("fingerprint", unique = true)])
internal data class SavedHost(
    @PrimaryKey val id: String,
    val label: String,
    val user: String,
    val fingerprint: String,
    val keyAlias: String?,
    @Embedded val contact: Contact? = null,
    val algorithm: String? = null,
    @ColumnInfo(defaultValue = "0") val paused: Boolean = false,
    @ColumnInfo(defaultValue = "0") val embedded: Boolean = false,
) {
    constructor(entry: ServerEntry, contact: Contact? = null) :
        this(entry.id, entry.label, entry.user, entry.fingerprint, entry.keyAlias, contact, entry.algorithm, embedded = entry.embedded)
    fun entry() = ServerEntry(id, label, user, fingerprint, keyAlias, algorithm, embedded)
}

@Entity
internal data class Initialized(@PrimaryKey val version: Int = 1)

@Dao
internal interface HostsDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun initialize(marker: Initialized): Long
    @Insert suspend fun insert(hosts: List<SavedHost>)
    @Query("SELECT * FROM SavedHost ORDER BY rowid") suspend fun all(): List<SavedHost>
    @Query("DELETE FROM SavedHost WHERE id = :id") suspend fun delete(id: String)
    @Query("UPDATE SavedHost SET paused=:paused WHERE id=:id")
    suspend fun pause(id: String, paused: Boolean)
    @Query("UPDATE SavedHost SET time=:time, goblins=:goblins, waiting=:waiting WHERE id=:id")
    suspend fun record(id: String, time: Long, goblins: Int, waiting: Int?)

    @Transaction
    suspend fun load(seed: List<SavedHost>): List<SavedHost> {
        if (initialize(Initialized()) != -1L) insert(seed)
        return all()
    }

    @Transaction
    suspend fun replace(old: String?, next: SavedHost?) {
        if (old != null) delete(old)
        if (next != null) insert(listOf(next))
    }
}

@Database(entities = [SavedHost::class, Initialized::class], version = 3, exportSchema = false)
internal abstract class HostsDatabase : RoomDatabase() {
    abstract fun hosts(): HostsDao
}

internal val hostsMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE SavedHost ADD COLUMN algorithm TEXT")
        db.execSQL("ALTER TABLE SavedHost ADD COLUMN paused INTEGER NOT NULL DEFAULT 0")
    }
}

internal val tailnetMigration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE SavedHost ADD COLUMN embedded INTEGER NOT NULL DEFAULT 0")
    }
}
