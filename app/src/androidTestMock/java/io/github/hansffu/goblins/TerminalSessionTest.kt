package io.github.hansffu.goblins

import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.RpcStream
import io.github.hansffu.goblins.sync.*
import java.io.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class TerminalSessionTest {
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
                    assertEquals(TerminalStatus.Detached, vm.status.value)
                    val after = manager.connections.value["desk"] as Connection.Live
                    assertEquals(live.connectionId, after.connectionId)
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
        }
    }
}
