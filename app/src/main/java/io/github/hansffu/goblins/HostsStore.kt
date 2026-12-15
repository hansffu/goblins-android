package io.github.hansffu.goblins

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.hansffu.goblins.protocol.RpcStream
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
) {
    constructor(entry: ServerEntry, contact: Contact? = null) :
        this(entry.id, entry.label, entry.user, entry.fingerprint, entry.keyAlias, contact, entry.algorithm)
    fun entry() = ServerEntry(id, label, user, fingerprint, keyAlias, algorithm)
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

@Database(entities = [SavedHost::class, Initialized::class], version = 2, exportSchema = false)
internal abstract class HostsDatabase : RoomDatabase() {
    abstract fun hosts(): HostsDao
}

internal val hostsMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE SavedHost ADD COLUMN algorithm TEXT")
        db.execSQL("ALTER TABLE SavedHost ADD COLUMN paused INTEGER NOT NULL DEFAULT 0")
    }
}

internal class HostsStore(context: Context, private val scope: CoroutineScope) {
    private val dao = Room.databaseBuilder(context, HostsDatabase::class.java, "hosts.db")
        .addMigrations(hostsMigration).build().hosts()
    internal val backend = Backend(context)
    private val lock = Mutex()
    // Coalesce bursts per entry without dropping a quiet Host’s last update.
    private val pending = MutableStateFlow<Map<ServerEntry, Contact>>(emptyMap())
    private val contacts = Channel<Unit>(Channel.CONFLATED)
    private val database = Room.databaseBuilder(context, ActionDatabase::class.java, "actions.db")
        .addMigrations(draftMigration).build()
    val drafts = database.drafts()
    private val actions = InboxActions(database.operations())
    val manager = ConnectionManager(scope, ServerStore { emptyList() }, actions,
        { entry, contact ->
            pending.update { it + (entry to contact) }
            contacts.trySend(Unit)
        },
        diagnostic = if (BuildConfig.DEBUG) ::connectionLog else null,
        errno = { (it as? android.system.ErrnoException)?.errno },
        open = ::openSaved)
    private val saved = MutableStateFlow<List<SavedHost>?>(null)
    val hosts = saved.asStateFlow()
    val error = MutableStateFlow<String?>(null)

    val background = BackgroundConnection(context)
    val notifications = Notifications(context, this, scope)
    private var contactWriteFailed = false

    private suspend fun openSaved(entry: ServerEntry): RpcStream {
        val stream = try {
            backend.open(entry)
        } catch (failure: ConnectionFailure) {
            if (failure.state == Connection.SignInFailed) pause(entry, true)
            throw failure
        }
        try {
            pause(entry, false)
            return stream
        } catch (failure: Throwable) {
            stream.close()
            throw failure
        }
    }

    private suspend fun pause(entry: ServerEntry, paused: Boolean) = lock.withLock {
        val rows = saved.value ?: return@withLock
        val row = rows.find { it.entry() == entry } ?: return@withLock
        if (row.paused == paused) return@withLock
        try {
            dao.pause(entry.id, paused)
            saved.value = rows.map { if (it == row) row.copy(paused = paused) else it }
        } catch (_: Exception) {
            error.value = "Couldn’t save sign-in status. Check this Host after restarting."
        }
    }

    init {
        scope.launch {
            try {
                actions.restore()
                val rows = dao.load(backend.seed)
                backend.cleanup(rows.mapNotNull { it.keyAlias }.toSet())
                lock.withLock { install(rows) }
            } catch (_: Exception) {
                error.value = "Couldn’t open saved Hosts. Restart the app to try again."
                return@launch
            }
            for (signal in contacts) {
                for ((entry, contact) in pending.getAndUpdate { emptyMap() }) record(entry, contact)
            }
        }
    }

    private suspend fun record(entry: ServerEntry, contact: Contact) = lock.withLock {
        val rows = saved.value.orEmpty()
        if (rows.none { it.entry() == entry }) return@withLock
        saved.value = rows.map { if (it.id == entry.id) it.copy(contact = contact) else it }
        try {
            dao.record(entry.id, contact.time, contact.goblins, contact.waiting)
            contactWriteFailed = false
        } catch (_: Exception) {
            if (!contactWriteFailed) error.value = "Couldn’t save last contact."
            contactWriteFailed = true
        }
    }

    private fun install(rows: List<SavedHost>) {
        manager.replace(rows.map { it.entry() }, rows.filter { it.paused }.map { it.id }.toSet())
        saved.value = rows
        try {
            actions.retainEntries(rows.map { it.id })
            drafts.prune(rows.map { it.id })
        } catch (_: Exception) {
            error.value = "Couldn’t clear actions for removed Hosts."
        }
    }

    // Finish a committed edit even if the destination disappears during the database write.
    suspend fun change(old: ServerEntry?, next: SavedHost?): String? = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            val rows = saved.value ?: return@withLock "Still loading Hosts."
            val entries = rows.map { it.entry() }
            if (old != null && old !in entries) return@withLock "This Host changed. Reopen Hosts."
            if (next != null) {
                (entries - listOfNotNull(old).toSet()).duplicate(next.entry())?.let {
                    return@withLock "Already saved as ${it.account}."
                }
            }
            try {
                dao.replace(old?.id, next)
            } catch (_: Exception) {
                return@withLock "Couldn’t save changes. Try again."
            }
            install(rows.filterNot { it.id == old?.id } + listOfNotNull(next))
            if (old != null && old == next?.entry()) manager.reconnect(old.id)
            old?.keyAlias?.takeIf { it != next?.keyAlias }?.let(::discard)
            null
        }
    }

    fun discard(alias: String) {
        scope.launch {
            lock.withLock {
                if (saved.value?.none { it.keyAlias == alias } == true) {
                    try {
                        backend.delete(alias)
                    } catch (_: Exception) {
                        error.value = "Couldn’t delete a phone key. Revoke it on the Host and restart the app."
                    }
                }
            }
        }
    }

    suspend fun publicKey(alias: String, create: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock { backend.publicKey(alias, create) }
    }

    suspend fun test(entry: ServerEntry): Connection = withContext(Dispatchers.IO) {
        ConnectionManager(this, ServerStore { listOf(entry) }, MemoryActions(), open = backend::open).use { probe ->
            probe.connections.map { it.getValue(entry.id) }.first { it !is Connection.Connecting }
        }
    }
}
