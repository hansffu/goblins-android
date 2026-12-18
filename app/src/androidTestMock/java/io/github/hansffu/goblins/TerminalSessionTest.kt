package io.github.hansffu.goblins

import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.RpcStream
import io.github.hansffu.goblins.protocol.SessionState
import io.github.hansffu.goblins.sync.*
import java.io.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class TerminalSessionTest {
    @Test fun streamEndChecksSessionBeforeTheStopNotification() = runBlocking {
        suspend fun verify(state: SessionState, exit: Int?, expected: TerminalStatus) = coroutineScope {
            val host = FakeServer().apply { seedOverview(true) }
            val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
            val input = PipedInputStream()
            val source = PipedOutputStream(input).apply { write(ByteArray(4)) }
            val sent = ByteArrayOutputStream()
            ConnectionManager(this, store, MemoryActions()) {
                object : TerminalTransport, RpcStream by host.connect() {
                    override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel {
                        host.setTerminalAttached(session, true)
                        return object : TerminalChannel {
                            override val input = input
                            override val output = sent
                            override val exitStatus = exit ?: 0
                            override fun close() = input.close()
                        }
                    }
                }
            }.use { manager ->
                val id = ItemId("desk", "s2")
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, id, live.instance, false, live.connectionId)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Live }
                    manager.connections.first { map ->
                        (map["desk"] as? Connection.Live)?.goblins?.single { it.id == id }?.terminalAttached == true
                    }
                    // Exercise both orderings: release before EOF or EOF before any notification.
                    if (state != SessionState.FAILED) {
                        host.setTerminalAttached(id.remote, false)
                        vm.status.first { it != TerminalStatus.Live }
                        assertEquals(TerminalStatus.Checking, vm.status.value)
                        withContext(Dispatchers.Main) { vm.text("ignore") }
                    }
                    host.endTerminalBeforeNotification(id.remote, state, exit)
                    source.use { it.write("final".encodeToByteArray()) }
                    vm.status.first { it != TerminalStatus.Live && it != TerminalStatus.Checking }
                    assertEquals(expected, vm.status.value)
                    assertEquals(exit, vm.confirmedExitCode)
                    assertEquals("final", vm.frame.value?.cells?.joinToString("") { it.text })
                    assertEquals(0, sent.size())
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
        withTimeout(10_000) {
            verify(SessionState.STOPPED, 0, TerminalStatus.Stopped)
            verify(SessionState.FAILED, 17, TerminalStatus.Stopped)
            verify(SessionState.RUNNING, null, TerminalStatus.Taken)
        }
    }

    @Test fun automaticReturnSurvivesAnotherBackgroundDuringReconnect() = runBlocking {
        val host = FakeServer().apply { seedOverview(true) }
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        val reconnect = CompletableDeferred<Unit>()
        var first = true
        ConnectionManager(this, store, MemoryActions()) {
            if (!first) reconnect.await()
            first = false
            MockTransport(host)
        }.use { manager ->
            withTimeout(10_000) {
                val id = ItemId("desk", "s1")
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, id, live.instance, false, live.connectionId)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Live }
                    vm.frame.first { !it?.cells.isNullOrEmpty() }
                    suspend fun attached(value: Boolean) = manager.connections.first { map ->
                        (map["desk"] as? Connection.Live)?.goblins?.single { it.id == id }?.terminalAttached == value
                    }
                    attached(true)
                    withContext(Dispatchers.Main) { vm.foreground(false) }
                    attached(false)
                    val frame = vm.frame.value
                    manager.reconnect("desk")
                    assertTrue(manager.connections.value["desk"] is Connection.Connecting)
                    withContext(Dispatchers.Main) {
                        vm.foreground(true)
                        assertEquals(TerminalStatus.Reattaching, vm.status.value)
                        vm.foreground(false)
                        assertEquals(TerminalStatus.Background, vm.status.value)
                        assertSame(frame, vm.frame.value)
                        vm.foreground(true)
                        assertEquals(TerminalStatus.Reattaching, vm.status.value)
                    }
                    reconnect.complete(Unit)
                    vm.status.first { it == TerminalStatus.Live }
                    attached(true)
                    assertNotEquals(live.connectionId, vm.connectionId)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }

    @Test fun shortViewportResizesOnlyChangedColumnsAndKeepsPreviousRows() = runBlocking {
        val host = FakeServer().apply { seedOverview(true) }
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        ConnectionManager(this, store, MemoryActions()) { MockTransport(host) }.use { manager ->
            withTimeout(10_000) {
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, ItemId("desk", "s1"), live.instance, false, live.connectionId)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Live }
                    withContext(Dispatchers.Main) { vm.size(60, 11) }
                    delay(200)
                    assertEquals(0, host.resizeRequests)
                    withContext(Dispatchers.Main) { vm.size(100, 8) }
                    val resized = vm.frame.first { it?.cols == 100 }
                    assertEquals(30, resized?.rows)
                    assertEquals(1, host.resizeRequests)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }

    @Test fun restoreWaitsForThePendingResizeReply() = runBlocking {
        val host = FakeServer().apply { seedOverview(true) }
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        ConnectionManager(this, store, MemoryActions()) { MockTransport(host) }.use { manager ->
            withTimeout(10_000) {
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, ItemId("desk", "s1"), live.instance, false, live.connectionId)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Live }
                    host.delayNext = "sessions.resize"
                    withContext(Dispatchers.Main) { vm.size(60, 12) }
                    while (host.delayNext != null) delay(10)
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    delay(200)
                    assertEquals(1, host.resizeRequests)
                    assertEquals(30, vm.frame.value?.rows)
                    host.releaseReply()
                    while (host.resizeRequests < 2) delay(10)
                    vm.frame.first { it?.rows == 30 }
                    assertEquals(2, host.resizeRequests)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }

    @Test fun refusedResizeKeepsTheGridLiveAndAllowsTheNextResize() = runBlocking {
        val host = FakeServer().apply { seedOverview(true); refuseResize = true }
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        ConnectionManager(this, store, MemoryActions()) { MockTransport(host) }.use { manager ->
            withTimeout(10_000) {
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, ItemId("desk", "s1"), live.instance, false, live.connectionId)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Live }
                    withContext(Dispatchers.Main) { vm.size(80, 40) }
                    while (host.refusedResizes == 0) delay(10)
                    withContext(Dispatchers.Main) { vm.text("still-live") }
                    val frame = vm.frame.first { it?.cells?.joinToString("") { cell -> cell.text }?.contains("still-live") == true }
                    assertEquals(60, frame?.cols)
                    assertEquals(30, frame?.rows)
                    assertEquals(TerminalStatus.Live, vm.status.value)
                    host.refuseResize = false
                    withContext(Dispatchers.Main) { vm.size(72, 32) }
                    vm.frame.first { it?.cols == 72 && it.rows == 32 }
                    assertEquals(TerminalStatus.Live, vm.status.value)
                    manager.reconnect("desk")
                    vm.status.first { it == TerminalStatus.Lost }
                    assertEquals(1, host.refusedResizes)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }

    @Test fun confirmedTakeoverReleasesImmediatelyAndReturnsOnlyWhenFree() = runBlocking {
        val host = FakeServer().apply { seedOverview(true); setTerminalAttached("s1", true) }
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        ConnectionManager(this, store, MemoryActions()) { MockTransport(host) }.use { manager ->
            withTimeout(10_000) {
                val id = ItemId("desk", "s1")
                suspend fun attached(value: Boolean) = manager.connections.first { connections ->
                    (connections["desk"] as? Connection.Live)?.goblins?.single { it.id == id }?.terminalAttached == value
                }["desk"] as Connection.Live
                val live = attached(true)
                val vm = TerminalSession(manager, id, live.instance, false, live.connectionId, takeover = true)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Live }
                    attached(true)
                    withContext(Dispatchers.Main) { vm.foreground(false) }
                    assertEquals(TerminalStatus.Background, vm.status.value)
                    assertNotNull(vm.frame.value)
                    withTimeout(2000) { attached(false) }
                    withContext(Dispatchers.Main) { vm.foreground(true) }
                    vm.status.first { it == TerminalStatus.Live }
                    attached(true)
                    withContext(Dispatchers.Main) { vm.foreground(false) }
                    attached(false)
                    host.setTerminalAttached("s1", true)
                    attached(true)
                    withContext(Dispatchers.Main) { vm.foreground(true) }
                    vm.status.first { it == TerminalStatus.TakenWhileAway }
                    attached(true)
                    assertEquals(TerminalStatus.TakenWhileAway, vm.status.value)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }

    @Test fun losingTheAttachRaceRequiresFreshConsent() = runBlocking {
        val host = FakeServer().apply { seedOverview(true); setTerminalAttached("s1", true) }
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        var attempts = 0
        ConnectionManager(this, store, MemoryActions()) {
            object : TerminalTransport, RpcStream by host.connect() {
                override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel {
                    attempts++
                    host.setTerminalAttached(session, true)
                    diagnostic.write("already attached".encodeToByteArray())
                    throw EOFException()
                }
            }
        }.use { manager ->
            withTimeout(10_000) {
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, ItemId("desk", "s1"), live.instance, false, live.connectionId, true)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Busy }
                    withContext(Dispatchers.Main) { vm.size(80, 30); vm.foreground(true) }
                    assertEquals(1, attempts)
                    assertEquals(TerminalStatus.Busy, vm.status.value)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }

    @Test fun cancelClosesALateChannelWithoutRevivingIt() = runBlocking {
        val host = FakeServer().apply { seedOverview(true); setTerminalAttached("s1", true) }
        val opening = CompletableDeferred<Unit>()
        val proceed = CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        ConnectionManager(this, store, MemoryActions()) {
            object : TerminalTransport, RpcStream by host.connect() {
                override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel {
                    opening.complete(Unit)
                    check(proceed.await(5, TimeUnit.SECONDS))
                    return object : TerminalChannel {
                        override val input = ByteArrayInputStream(ByteArray(4))
                        override val output = ByteArrayOutputStream()
                        override val exitStatus = 0
                        override fun close() { closed.complete(Unit) }
                    }
                }
            }
        }.use { manager ->
            withTimeout(10_000) {
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, ItemId("desk", "s1"), live.instance, false, live.connectionId, true)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    opening.await()
                    withContext(Dispatchers.Main) { vm.detach(); vm.foreground(false); vm.foreground(true) }
                    proceed.countDown()
                    closed.await()
                    assertEquals(TerminalStatus.Cancelled, vm.status.value)
                    assertNull(vm.frame.value)
                } finally {
                    proceed.countDown()
                    vm.viewModelScope.cancel()
                }
            }
        }
    }

    @Test fun backReleasesBlockedWriterAndKeepsRpcConnected() = runBlocking {
        val host = FakeServer().apply { seedOverview(true) }
        val writing = CompletableDeferred<Unit>()
        val aborted = CountDownLatch(1)
        val released = CompletableDeferred<Unit>()
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        ConnectionManager(this, store, MemoryActions()) {
            object : TerminalTransport, RpcStream by host.connect() {
                override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel {
                    host.setTerminalAttached(session, true)
                    return object : TerminalChannel {
                        override val input = PipedInputStream()
                        val source = PipedOutputStream(input).apply { write(ByteArray(4)) }
                        override val exitStatus = -1
                        override val output = object : OutputStream() {
                            override fun write(b: Int) {
                                writing.complete(Unit)
                                check(aborted.await(5, TimeUnit.SECONDS))
                            }
                        }
                        override fun abort() = aborted.countDown()
                        override fun close() {
                            source.close()
                            host.setTerminalAttached(session, false)
                            released.complete(Unit)
                        }
                    }
                }
            }
        }.use { manager ->
            withTimeout(10_000) {
                val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                val vm = TerminalSession(manager, ItemId("desk", "s1"), live.instance, false)
                try {
                    withContext(Dispatchers.Main) { vm.size(60, 30) }
                    vm.status.first { it == TerminalStatus.Live }
                    withContext(Dispatchers.Main) { vm.paste("test") }
                    writing.await()
                    withContext(Dispatchers.Main) { vm.detach() }
                    withTimeout(2500) { released.await() }
                    assertEquals(TerminalStatus.Cancelled, vm.status.value)
                    val after = manager.connections.value["desk"] as Connection.Live
                    assertEquals(live.connectionId, after.connectionId)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }
}
