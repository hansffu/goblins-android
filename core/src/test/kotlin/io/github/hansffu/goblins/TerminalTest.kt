@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.RpcStream
import io.github.hansffu.goblins.sync.*
import java.io.*
import kotlin.test.*
import kotlinx.coroutines.test.*

class TerminalTest {
    @Test fun snapshotLeavesLiveBytesUntouched() {
        val input = byteArrayOf(0, 0, 0, 3, -1, 0, 3, 27, 91).inputStream()
        assertContentEquals(byteArrayOf(-1, 0, 3), input.readTerminalSnapshot())
        assertEquals(27, input.read())
        val empty = byteArrayOf(0, 0, 0, 0, 42).inputStream()
        assertTrue(empty.readTerminalSnapshot().isEmpty())
        assertEquals(42, empty.read())
        assertFailsWith<EOFException> { byteArrayOf(0, 0, 0, 2, 3).inputStream().readTerminalSnapshot() }
        assertFailsWith<IllegalArgumentException> { byteArrayOf(127, -1, -1, -1).inputStream().readTerminalSnapshot() }
    }

    @Test fun commandUsesOnlyExactIdentifiersAndRowsFirst() {
        val grid = GridSize(61, 32)
        assertEquals("goblins attach abc-s1 --instance abc --snapshot --size 32x61",
            terminalCommand("abc-s1", "abc", grid))
        for (unsafe in listOf("", "--help", "s1 s2", "x;echo", "x\ny", "$(pwd)")) {
            assertFailsWith<IllegalArgumentException> { terminalCommand(unsafe, "abc", grid) }
            assertFailsWith<IllegalArgumentException> { terminalCommand("abc-s1", unsafe, grid) }
        }
    }

    @Test fun targetIsBoundToOneConnectionAndRequiresExplicitDetach() = runTest {
        val server = FakeServer().apply { seedOverview(true) }
        val store = ServerStore { listOf(ServerEntry("a", "desk", "dev")) }
        val id = ItemId("a", "s1")
        val grid = GridSize(60, 30)
        var opens = 0
        ConnectionManager(backgroundScope, store, MemoryActions()) {
            object : TerminalTransport, RpcStream by server.connect() {
                override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel {
                    opens++
                    server.setTerminalAttached(session, true)
                    return object : TerminalChannel {
                        override val input = InputStream.nullInputStream()
                        override val output = OutputStream.nullOutputStream()
                        override val exitStatus = 0
                        override fun close() = server.setTerminalAttached(session, false)
                    }
                }
            }
        }.use { manager ->
            runCurrent()
            fun live() = manager.connections.value["a"] as Connection.Live
            val instance = live().instance
            assertNull(manager.terminal(id, "other"))
            assertNull(manager.terminal(id.copy(entry = "b"), instance))
            assertNull(manager.terminal(id.copy(remote = "lead"), instance))
            val target = assertNotNull(manager.terminal(id, instance))
            val sink = OutputStream.nullOutputStream()
            target.attach(grid, sink).use {
                runCurrent()
                assertTrue(live().goblins.single { it.id == id }.terminalAttached)
                assertFailsWith<IllegalStateException> { target.attach(grid, sink) }
                target.resize(GridSize(80, 24))
            }
            runCurrent()
            assertFalse(live().goblins.single { it.id == id }.terminalAttached)
            assertFailsWith<IllegalStateException> { target.resize(grid) }
            assertFailsWith<IllegalStateException> { target.detachConsumer { true } }
            server.setTerminalAttached("s1", true)
            runCurrent()
            assertFailsWith<IllegalStateException> { target.detachConsumer { false } }
            target.detachConsumer { true }
            runCurrent()
            assertFalse(live().goblins.single { it.id == id }.terminalAttached)
            server.setTerminalAttached("s1", true)
            runCurrent()
            manager.reconnect("a")
            runCurrent()
            assertNotEquals(target.connectionId, live().connectionId)
            assertFailsWith<IllegalStateException> { target.attach(grid, sink) }
            assertFails { target.resize(grid) }
            assertFailsWith<IOException> { target.detachConsumer { true } }
            assertTrue(live().goblins.single { it.id == id }.terminalAttached)
            assertEquals(1, opens)
        }
    }
}
