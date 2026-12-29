package io.github.hansffu.goblins.persistence

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val draftMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Operation ADD COLUMN instance TEXT")
        db.execSQL("""CREATE TABLE Draft (entry TEXT NOT NULL, instance TEXT NOT NULL, goblin TEXT NOT NULL,
            thread TEXT NOT NULL, body TEXT NOT NULL, subject TEXT, parent TEXT, seen TEXT,
            failed INTEGER NOT NULL, suggestion INTEGER NOT NULL, PRIMARY KEY(entry,instance,goblin,thread))""")
    }
}

// Direct messages repeat every parameter when checked again.
internal val directMigration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Operation ADD COLUMN direct INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE Operation ADD COLUMN subject TEXT")
        db.execSQL("ALTER TABLE Operation ADD COLUMN resolved INTEGER NOT NULL DEFAULT 0")
    }
}

@Entity(primaryKeys = ["entry", "instance", "goblin", "thread"])
internal data class Draft(
    val entry: String, val instance: String, val goblin: String, val thread: String,
    val body: String = "", val subject: String? = null, val parent: String? = null,
    val seen: String? = null, val failed: Boolean = false, val suggestion: Boolean = false,
)

@Dao
internal interface Drafts {
    @Query("SELECT * FROM Draft") suspend fun all(): List<Draft>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(draft: Draft)
    @Delete suspend fun remove(draft: Draft)
    @Query("DELETE FROM Draft WHERE entry NOT IN (:entries)") fun prune(entries: List<String>)
}
