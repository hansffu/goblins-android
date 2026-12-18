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

    @Test fun sharedCommandAndOptionalName() {
        assertEquals("goblins terminal attach abc-s1 t2 --snapshot --size 32x61",
            terminalCommand("abc-s1", "abc", GridSize(61, 32), "t2"))
        for (invalid in listOf("", "server", "t1;echo", "--help", "t1 t2"))
            assertFails { terminalCommand("abc-s1", "abc", GridSize(61, 32), invalid) }
        assertFails { terminalCommand("abc-s1", "abc", GridSize(501, 32), "t2") }
        for (name in listOf("", "logs-1_a", "t2x", "a".repeat(32))) assertTrue(validTerminalName(name))
        for (name in listOf("1a", "t02", "Test", "a b", "a".repeat(33))) assertFalse(validTerminalName(name))
    }

    @Test fun sharedOperationsAreScopedToHostInstanceConnectionSessionAndId() = runTest {
        val servers = listOf("a", "b").associateWith {
            FakeServer().apply {
                seedOverview(true)
                addShared("s1", agent = true, preview = "first\nlast\n", attached = true)
                addShared("s2", attached = true)
            }
        }
        val a = servers.getValue("a")
        val store = ServerStore { servers.keys.map { ServerEntry(it, it, "dev") } }
        ConnectionManager(backgroundScope, store, MemoryActions()) { entry ->
            val server = servers.getValue(entry.id)
            object : TerminalTransport, RpcStream by server.connect() {
                override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel =
                    error("must never attach Main")
                override fun attachShared(session: String, instance: String, terminal: String, size: GridSize,
                                          diagnostic: OutputStream): TerminalChannel {
                    val release = server.attachShared(session, terminal) {}
                    return object : TerminalChannel {
                        override val input = InputStream.nullInputStream()
                        override val output = OutputStream.nullOutputStream()
                        override val exitStatus = 0
                        override fun close() = release()
                    }
                }
            }
        }.use { manager ->
            runCurrent()
            val id = ItemId("a", "s1")
            val host = manager.connections.value["a"] as Connection.Live
            val api = manager.sharedTerminals(id, host.instance, host.connectionId)!!
            assertEquals("last", api.preview("t1"))
            assertEquals("shell", api.create("").label)
            runCurrent()
            assertEquals(2, api.list().size)
            assertNull(manager.terminal(id, host.instance, "shell"))
            val one = manager.terminal(id, host.instance, "t1")!!
            assertFails { one.detachConsumer { false } }
            one.detachConsumer { true }
            runCurrent()
            val stream = one.attach(GridSize(80, 24), OutputStream.nullOutputStream())
            runCurrent()
            one.resize(GridSize(66, 33))
            assertEquals(66, api.list().first().cols.toInt())
            assertEquals(80, api.list().last().cols.toInt())
            one.detachConsumer { true }
            a.attachShared("s1", "t1") { }
            stream.close()
            assertTrue(api.list().first().attached)
            one.close!!()
            runCurrent()
            assertEquals("t2", api.list().single().id)
            assertTrue(a.shared("s2").single().attached)
            assertTrue(servers.getValue("b").shared("s1").single().attached)
            val two = manager.terminal(id, host.instance, "t2")!!
            manager.reconnect("a")
            runCurrent()
            assertFails { two.close!!() }
            assertFails { api.create("again") }
            assertEquals(1, a.sharedCreates)
            a.restart()
            manager.reconnect("a")
            runCurrent()
            assertNull(manager.terminal(id, host.instance, "t2"))
            assertTrue(a.shared("s1").isEmpty())
        }
    }

    @Test fun lostCreateReplyLeavesOneShellAndLimitRefusalCreatesNothing() = runTest {
        val server = FakeServer().apply { seedOverview(true) }
        val id = ItemId("a", "s1")
        val store = ServerStore { listOf(ServerEntry("a", "desk", "dev")) }
        ConnectionManager(backgroundScope, store, MemoryActions()) { server.connect() }.use { manager ->
            fun api(): SharedTerminals {
                val host = manager.connections.value["a"] as Connection.Live
                return manager.sharedTerminals(id, host.instance, host.connectionId)!!
            }
            runCurrent()
            val original = api()
            server.dropNextReply = true
            assertFails { original.create("") }
            manager.reconnect("a")
            runCurrent()
            assertEquals("shell", api().list().single().label)
            assertEquals(1, server.sharedCreates)
            repeat(15) { server.addShared("s1") }
            val refusal = assertFailsWith<io.github.hansffu.goblins.protocol.RpcError> { api().create("logs") }
            assertEquals(-32010, refusal.code)
            assertEquals(1, server.sharedCreates)
            assertEquals(16, api().list().size)
        }
    }
}
