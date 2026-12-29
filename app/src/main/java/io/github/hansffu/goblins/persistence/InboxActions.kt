package io.github.hansffu.goblins.persistence

import androidx.room.*
import io.github.hansffu.goblins.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Entity
internal data class Operation(
    @PrimaryKey val key: String,
    val entry: String,
    val goblin: String,
    val body: String,
    val target: String?,
    val parent: String?,
    val decision: Boolean?,
    val approval: String?,
    val pending: Boolean = true,
    val instance: String? = null,
    @ColumnInfo(defaultValue = "0") val direct: Boolean = false,
    val subject: String? = null,
    @ColumnInfo(defaultValue = "0") val resolved: Boolean = false,
) {
    fun send() = Send(ItemId(entry, key), ItemId(entry, goblin), body, target, parent, decision, approval, instance,
        direct, subject, resolved)
}

@Dao
internal interface Operations {
    @Query("SELECT * FROM Operation WHERE pending = 1") fun pending(): List<Operation>
    @Query("SELECT EXISTS(SELECT 1 FROM Operation WHERE `key` = :key)") fun used(key: String): Boolean
    @Insert fun insert(row: Operation)
    @Query("""DELETE FROM Draft WHERE entry=:entry AND instance=:instance AND goblin=:goblin
        AND thread=:thread AND body=:body""")
    fun consumeDraft(entry: String, instance: String, goblin: String, thread: String, body: String)
    @Transaction fun dispatch(row: Operation) {
        insert(row)
        row.instance?.takeUnless { row.key.startsWith("raid-") || row.key.startsWith("run-") }?.let { consumeDraft(row.entry, it, row.goblin, row.target.orEmpty(), row.body) }
    }
    @Query("DELETE FROM Operation WHERE entry NOT IN (:entries)") fun prune(entries: List<String>)
    @Query("UPDATE Operation SET pending=0, body='', approval=NULL, subject=NULL WHERE `key`=:key") fun resolve(key: String)
}

@Database(entities = [Operation::class, Draft::class], version = 3, exportSchema = false)
internal abstract class ActionDatabase : RoomDatabase() {
    abstract fun operations(): Operations
    abstract fun drafts(): Drafts
}

// The manager calls this on its IO scope, inside the serialized pre-write hook.
internal class InboxActions(private val dao: Operations) : ActionStore {
    private val pending = MutableStateFlow(emptyMap<ItemId, Send>())
    override val outstanding = pending.asStateFlow()
    fun restore() {
        pending.value = dao.pending().map { it.send() }.associateBy { it.operation }
    }
    @Synchronized fun retainEntries(entries: List<String>) {
        dao.prune(entries)
        pending.value = pending.value.filterKeys { it.entry in entries }
    }

    override fun hasUsed(operation: ItemId) = dao.used(operation.remote)

    @Synchronized override fun record(send: Send) {
        if (hasUsed(send.operation)) throw DuplicateOperation()
        dao.dispatch(Operation(send.operation.remote, send.goblin.entry, send.goblin.remote,
            send.body, send.target, send.parent, send.decision, send.approval, instance = send.instance,
            direct = send.direct, subject = send.subject, resolved = send.resolved))
        pending.value += send.operation to send
    }

    @Synchronized override fun resolve(send: Send) {
        dao.resolve(send.operation.remote)
        pending.value -= send.operation
    }
}
