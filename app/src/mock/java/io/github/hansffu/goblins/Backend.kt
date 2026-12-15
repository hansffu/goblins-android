package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.RpcStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay

internal class Backend {
    private val hosts = ConcurrentHashMap<String, FakeServer>()
    val seed = listOf(
        SavedHost(ServerEntry("desk", "hansf-desktop", "hansf", "mock-hansf-desktop")),
        SavedHost(ServerEntry("lab", "hetzner-1", "dev", "mock-hetzner-1", "mock-lab")),
        SavedHost(ServerEntry("build", "build-box", "hansf", "mock-build-box"), Contact(1797273600000, 3, 0)),
    )
    fun cleanup(keep: Set<String>) = Unit
    fun delete(alias: String) = Unit
    fun publicKey(alias: String, create: Boolean) = "Mock public key · $alias"

    suspend fun open(entry: ServerEntry): RpcStream {
        val name = entry.label.lowercase().trimEnd('.')
        if (name == "slow") delay(32_000)
        if (name == "build-box" || name == "offline") throw IOException()
        val pin = "mock-" + if (name == "desktop-alias") "hansf-desktop" else name
        if (entry.fingerprint.isEmpty()) throw ConnectionFailure(Connection.Verify(pin, "ssh-ed25519"))
        if (entry.fingerprint != pin || name == "changed") throw ConnectionFailure(Connection.KeyChanged)
        if (name == "denied") throw ConnectionFailure(Connection.SignInFailed)
        if (name == "missing") throw ConnectionFailure(Connection.NoServer)
        return hosts.computeIfAbsent(name) {
            FakeServer { System.currentTimeMillis().toULong() }.apply {
                when (name) {
                    "hansf-desktop" -> seedOverview(true, withHistory = true)
                    "hetzner-1" -> seedOverview(false)
                    "newer" -> api = 2
                    "empty" -> seedEmpty()
                }
            }
        }.connect()
    }
}
