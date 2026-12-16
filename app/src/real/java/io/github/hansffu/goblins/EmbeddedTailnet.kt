package io.github.hansffu.goblins

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.klethron.tsnet.NodeStatus
import com.klethron.tsnet.StateStore
import com.klethron.tsnet.TailnetNode
import io.github.hansffu.goblins.hosts.*
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// One store and one node for the application, shared by probes and saved connections.
internal class EmbeddedTailnet(private val context: Context?) : Tailnet {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val file get() = File(requireNotNull(context).noBackupFilesDir, "tailnet.db")
    private val status = MutableStateFlow<NodeStatus?>(null)
    private val current = MutableStateFlow(TailnetState())
    override val state = current.asStateFlow()
    @Volatile private var node: TailnetNode? = null
    private var database: SQLiteDatabase? = null

    init {
        if (context != null) scope.launch {
            lock.withLock {
                if (file.exists() && node == null) start()
            }
        }
    }

    private fun start(): TailnetNode? {
        current.value = TailnetState(message = "Connecting to Tailscale…", canSignIn = false)
        try {
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            database = db
            val active = TailnetNode.start(requireNotNull(context), NodeStore(db), "goblins-android")
            node = active
            scope.launch { watch(active) }
            return active
        } catch (_: Exception) {
            failed()
        } catch (_: LinkageError) {
            failed()
        }
        return null
    }

    private fun failed() {
        close()
        current.value = TailnetState(message = "Couldn’t start Tailscale. Try signing in again.")
    }

    private fun close() {
        val previous = node
        node = null
        previous?.close()
        database?.close()
        database = null
        status.value = null
    }

    private suspend fun watch(active: TailnetNode) {
        var last: NodeStatus? = null
        try {
            while (node === active) {
                val next = active.awaitStatus(last, Duration.ofMinutes(5))
                if (last === next) continue
                last = next
                lock.withLock {
                    if (node !== active) return
                    current.value = next.snapshot()
                    status.value = next
                }
            }
        } catch (_: IOException) {
            lock.withLock { if (node === active) failed() }
        }
    }

    override suspend fun signIn(): String? = withContext(Dispatchers.IO) {
        val active = lock.withLock {
            val existing = node
            if (existing == null) start()
            else {
                val previous = status.value
                if (previous?.state() == NodeStatus.State.NEEDS_LOGIN && previous.loginUrl() == null)
                    existing.login()
                existing
            }
        } ?: return@withContext null
        val next = withTimeoutOrNull(30_000) {
            status.filterNotNull().first {
                it.loginUrl() != null || it.state() == NodeStatus.State.RUNNING ||
                    it.state() == NodeStatus.State.NEEDS_APPROVAL
            }
        } ?: throw IOException("Tailscale sign-in timed out")
        next.loginUrl().takeIf { node === active }
    }

    override suspend fun signOut() = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            node?.logout(Duration.ofSeconds(15))
            close()
            SQLiteDatabase.deleteDatabase(file)
            current.value = TailnetState()
        }
    }

    fun connect(host: String, port: Int) =
        (node ?: throw IOException("Tailscale unavailable")).connect(host, port, Duration.ofSeconds(15))
}

private fun NodeStatus.snapshot(): TailnetState {
    val running = state() == NodeStatus.State.RUNNING
    val message = error() ?: when (state()) {
        NodeStatus.State.RUNNING -> null
        NodeStatus.State.NEEDS_APPROVAL -> "Approve this device in the Tailscale admin console."
        NodeStatus.State.NEEDS_LOGIN -> if (revocation() != null) "Tailscale access ended. Sign in again."
            else "Finish signing in to Tailscale in your browser."
        NodeStatus.State.STOPPED -> "Tailscale stopped. Retry signing out."
        else -> "Connecting to Tailscale…"
    }
    val peers = if (running) peers().map { Computer(it.dnsName(), it.online()) }
        .sortedWith(compareByDescending<Computer> { it.online }.thenBy { it.name }) else emptyList()
    return TailnetState(loginName() ?: tailnetName(), running, peers, message,
        canSignIn = state() == NodeStatus.State.NEEDS_LOGIN || loginUrl() != null,
        canSignOut = running || loginName() != null || state() == NodeStatus.State.NEEDS_APPROVAL)
}

internal class NodeStore(private val db: SQLiteDatabase) : StateStore {
    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS records (name TEXT PRIMARY KEY, value BLOB NOT NULL)")
    }

    override fun read(key: String): ByteArray? =
        db.rawQuery("SELECT value FROM records WHERE name = ?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getBlob(0) else null
        }

    override fun write(key: String, value: ByteArray?) {
        if (value == null) db.delete("records", "name = ?", arrayOf(key))
        else db.execSQL("INSERT OR REPLACE INTO records VALUES (?, ?)", arrayOf(key, value))
    }
}
