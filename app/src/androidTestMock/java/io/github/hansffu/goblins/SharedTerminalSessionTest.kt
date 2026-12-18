package io.github.hansffu.goblins

import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class SharedTerminalSessionTest {
    @Test fun interruptedStreamReconnectsButRestartDropsSelection() = runBlocking {
        val server = FakeServer().apply { seedOverview(true) }
        val shell = server.addShared("s2")
        val sibling = server.addShared("s2", "server")
        val gate = CompletableDeferred<Unit>()
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        var first = true
        ConnectionManager(this, store, MemoryActions()) {
            if (!first) gate.await()
            first = false
            MockTransport(server)
        }.use { manager ->
            withTimeout(15_000) {
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, ItemId("desk", "s2"), live.instance, false,
                    live.connectionId, shared = shell)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Live }
                    withContext(Dispatchers.Main) { vm.size(80, 40) }
                    vm.frame.first { it?.rows == 40 }
                    assertEquals(sibling, server.shared("s2").last())
                    manager.reconnect("desk")
                    vm.status.first { it == TerminalStatus.Lost }
                    withContext(Dispatchers.Main) { vm.text("exit\r") }
                    gate.complete(Unit)
                    vm.status.first { it == TerminalStatus.Live || it == TerminalStatus.Ended }
                    assertEquals(TerminalStatus.Live, vm.status.value)
                    assertNotEquals(live.connectionId, vm.connectionId)
                    assertTrue(server.shared("s2").first().attached)
                    server.restart()
                    manager.reconnect("desk")
                    vm.status.first { it == TerminalStatus.Restarted }
                    assertTrue(server.shared("s2").isEmpty())
                    assertEquals(0, server.sharedCreates)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }

    @Test fun competitorWinsDuringConfirmedTakeoverWithoutSecondDetach() = runBlocking {
        val server = FakeServer().apply { seedOverview(true) }
        val shell = server.addShared("s2", attached = true)
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        ConnectionManager(this, store, MemoryActions()) { MockTransport(server) }.use { manager ->
            withTimeout(12_000) {
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, ItemId("desk", "s2"), live.instance, false,
                    live.connectionId, takeover = true, shared = shell)
                try {
                    server.delayNext = "terminals.detach"
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    while (server.delayNext != null) delay(10)
                    server.attachShared("s2", shell.id) {}
                    manager.connections.first { map ->
                        val host = map["desk"] as? Connection.Live
                        host?.goblins?.single { it.id.remote == "s2" }?.terminals?.single()?.attached == true
                    }
                    server.releaseReply()
                    vm.status.first { it == TerminalStatus.Busy }
                    withContext(Dispatchers.Main) { vm.detach() }
                    assertEquals(1, server.sharedDetaches)
                    assertTrue(server.shared("s2").single().attached)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }
}
