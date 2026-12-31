package io.github.hansffu.goblins

import io.github.hansffu.goblins.persistence.SavedHost
import io.github.hansffu.goblins.hosts.*
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.RpcStream
import java.io.IOException
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.preferences.SharedPreferencesMigration

private val android.content.Context.snapshotStore by preferencesDataStore("mock-snapshot",
    produceMigrations = { listOf(SharedPreferencesMigration(it, "mock-snapshot")) })

internal class Backend(context: android.content.Context? = null) {
    val tailnet: Tailnet = object : Tailnet {
        override val state = MutableStateFlow(TailnetState())
        override suspend fun signIn(): String? {
            state.value = TailnetState("dev@example.com", connected = true, canSignOut = true,
                computers = listOf(Computer("studio.mock.ts.net", true), Computer("lab.mock.ts.net", true),
                    Computer("offline.mock.ts.net", false)))
            return null
        }
        override suspend fun signOut() {
            val peers = state.value.computers
            state.value = TailnetState()
            peers.forEach { hosts[it.name]?.disconnect() }
        }
    }
    // The seeded question is the same wait after a cold start. Keep its Server
    // timestamp stable while using the live clock for subsequent mutations.
    private val snapshot = context?.snapshotStore
    private suspend fun snapshotTime(): ULong {
        val key = longPreferencesKey("time")
        val now = System.currentTimeMillis()
        val saved = snapshot?.edit { if (it[key] == null) it[key] = now }
        return (saved?.get(key) ?: now).toULong()
    }
    internal val hosts = ConcurrentHashMap<String, FakeServer>()
    private val resources = context?.resources
    private val chats = ConcurrentHashMap<FakeServer, MockChat>()
    val seed = listOf(
        SavedHost(ServerEntry("desk", "hansf-desktop", "hansf", "mock-hansf-desktop")),
        SavedHost(ServerEntry("lab", "hetzner-1", "dev", "mock-hetzner-1", "mock-lab")),
        SavedHost(ServerEntry("build", "build-box", "hansf", "mock-build-box"), Contact(1797273600000, 3, 0)),
    )
    fun cleanup(keep: Set<String>) = Unit
    fun delete(alias: String) = Unit
    fun publicKey(alias: String, create: Boolean) = "Mock public key · $alias"

    // Opt-in, process-local timer. It cannot wake a frozen process. Comparing
    // scheduled and actual times distinguishes a frozen fixture from delivery.
    private fun FakeServer.scheduleQuestion() {
        val start = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i("GoblinsProbe", "Question due at elapsedMs=${start + 90_000}")
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            android.util.Log.i("GoblinsProbe", "Publishing at elapsedMs=${android.os.SystemClock.elapsedRealtime()}")
            askAgain("c3")
            setBlocking("c3", true)
            askAgain("c4")
            setBlocking("c4", true)
        }, 90_000)
    }

    suspend fun open(entry: ServerEntry): RpcStream {
        val name = entry.label.lowercase().trimEnd('.')
        if (entry.embedded && tailnet.state.value.computers.none { it.name == name && it.online }) throw IOException()
        if (name == "slow") delay(32_000)
        if (name == "build-box" || name == "offline") throw IOException()
        val pin = "mock-" + if (name == "desktop-alias") "hansf-desktop" else name
        if (entry.fingerprint.isEmpty()) throw ConnectionFailure(Connection.Verify(pin, "ssh-ed25519"))
        if (entry.fingerprint != pin || name == "changed") throw ConnectionFailure(Connection.KeyChanged)
        if (name == "denied") throw ConnectionFailure(Connection.SignInFailed)
        if (name == "missing") throw ConnectionFailure(Connection.NoServer)
        if (BuildConfig.EXTERNAL_PROBE && name == "hansf-desktop") {
            val socket = withContext(Dispatchers.IO) { Socket("127.0.0.1", 38761) }
            return object : RpcStream {
                override suspend fun read(buffer: ByteArray, offset: Int, length: Int) =
                    withContext(Dispatchers.IO) { socket.getInputStream().read(buffer, offset, length) }
                override suspend fun write(bytes: ByteArray) {
                    withContext(Dispatchers.IO) { socket.getOutputStream().write(bytes) }
                }
                override fun close() = socket.close()
            }
        }
        val seededAt = snapshotTime()
        val server = hosts.computeIfAbsent(name) {
            FakeServer { System.currentTimeMillis().toULong() }.apply {
                when (name) {
                    "hansf-desktop" -> {
                        seedOverview(true, withHistory = true, seededAt = seededAt, chat = true)
                        if (BuildConfig.BACKGROUND_PROBE) scheduleQuestion()
                    }
                    "hetzner-1" -> seedOverview(false, seededAt = seededAt)
                    "newer" -> api = 2
                    "empty" -> seedEmpty()
                }
            }
        }
        return MockTransport(server, chats.computeIfAbsent(server) { MockChat() }, resources)
    }
}
