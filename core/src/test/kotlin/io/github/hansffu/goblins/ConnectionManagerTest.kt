@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import io.github.hansffu.goblins.sync.ConnectionManager.RetryTrigger
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*

class ConnectionManagerTest {
    private class TransportFailure(cause: Throwable) : java.io.IOException("https://private-host/private-id", cause) {
        val privateDetail = "account@private-host"
    }

    @Test fun diagnosticsExposeOnlyStateRetryFailureTypesAndErrno() = runTest {
        val events = mutableListOf<String>()
        val one = ServerStore { listOf(ServerEntry("private-id", "private-host", "private-user")) }
        var attempts = 0
        val cause = java.net.SocketException("account@private-host 192.0.2.1")
        ConnectionManager(backgroundScope, one, actions, diagnostic = { events.add(it) },
            errno = { if (it === cause) 13 else null }) {
            if (++attempts == 1) throw TransportFailure(cause)
            a.connect()
        }.use { manager ->
            runCurrent()
            manager.retryDisconnected(RetryTrigger.FOREGROUND)
            runCurrent()
            assertEquals(listOf("state=Connecting", "failure=TransportFailure cause=SocketException errno=13", "state=Offline",
                "retry=FOREGROUND", "state=Connecting", "state=Live"), events)
        }
    }

    @Test fun slowConnectionCountsOnlyAfterThirtySecondsAndClearsWhenConnected() = runTest {
        val gate = CompletableDeferred<Unit>()
        ConnectionManager(backgroundScope, servers, actions) {
            if (it.id == "a") gate.await()
            hosts.getValue(it.id).connect()
        }.use { manager ->
            fun overview() = Overview(manager.entries, manager.connections.value)
            advanceTimeBy(30_000)
            assertEquals(0, overview().attention)
            runCurrent()
            assertEquals(1, overview().attention)
            assertEquals(Connection.Connecting(slow = true), manager.connections.value["a"])
            gate.complete(Unit)
            runCurrent()
            assertEquals(0, overview().attention)
            assertEquals(2, overview().connected.size)
        }
    }

    private val a = FakeServer { 123uL }
    private val b = FakeServer()
    private val hosts = mapOf("a" to a, "b" to b)
    private val servers = ServerStore { hosts.keys.map { ServerEntry(it, "Home", "dev") } }
    private val actions = MemoryActions()
    private val send = Send(ItemId("a", "key"), ItemId("a", "s1"), "Hello 🌍")

    private fun TestScope.start() = ConnectionManager(backgroundScope, servers, actions) {
        hosts.getValue(it.id).connect()
    }.also { runCurrent() }

    private fun ConnectionManager.live(id: String = "a") =
        assertIs<Connection.Live>(connections.value[id])

    @Test fun independentHostsRestartAndNameReuse() = runTest {
        val manager = start()
        val before = manager.live()
        val other = manager.live("b")
        assertNotEquals(before.goblins, other.goblins)
        a.restart()
        runCurrent()
        assertEquals(Connection.Offline, manager.connections.value["a"])
        assertEquals(other, manager.live("b"))
        b.replaceGoblin()
        runCurrent()
        assertEquals("s2", manager.live("b").goblins.single().id.remote)
        advanceTimeBy(1000)
        runCurrent()
        assertNotEquals(before.instance, manager.live().instance)
        assertEquals(before.goblins, manager.live().goblins)
        assertEquals(2, a.subscriptions)
        assertEquals(1, b.subscriptions)
        a.replaceGoblin()
        runCurrent()
        val replacement = manager.live().goblins.single()
        assertEquals(before.goblins.single().agentName, replacement.agentName)
        assertNotEquals(before.goblins.single().id, replacement.id)
        assertEquals(Outcome.Rejected, manager.send(send))
        assertEquals(0, a.sends)
    }

    @Test fun oversizedInitialAndChangedSnapshotsStopUntilExplicitReconnect() = runTest {
        a.oversized = true
        val manager = start()
        advanceTimeBy(60_000)
        assertEquals(Incompatibility.FRAME_LIMIT, assertIs<Connection.Incompatible>(manager.connections.value["a"]).reason)
        assertEquals(1, a.subscriptions)
        manager.live("b")
        a.oversized = false
        manager.reconnect("a")
        runCurrent()
        manager.live()
        a.oversized = true
        a.replaceGoblin()
        runCurrent()
        advanceTimeBy(60_000)
        assertIs<Connection.Incompatible>(manager.connections.value["a"])
        assertEquals(2, a.subscriptions)
    }

    @Test fun anotherClientResolvesOpenConversationAndReconnectRefreshesIt() = runTest {
        val manager = start()
        assertEquals(Outcome.Accepted(ItemId("a", "m1")), manager.send(send))
        runCurrent()
        assertTrue(manager.unconfirmed.value.isEmpty())
        val open = manager.live().conversations.single()
        assertEquals("open", open.status)
        assertEquals(send.body, open.messages.single().body)
        HostClient.connect(this, a.connect()).use {
            it.call(Host.ThreadsSetStatus, ThreadStatusParams("resolve", open.id.remote, ThreadStatus.RESOLVED))
        }
        runCurrent()
        assertEquals(open.copy(status = "resolved"), manager.live().conversations.single())
        a.restart()
        runCurrent()
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(open.copy(status = "resolved"), manager.live().conversations.single())
        assertTrue(manager.live("b").conversations.isEmpty())
    }

    @Test fun definiteRejectionClearsOnlyThatAction() = runTest {
        val manager = start()
        val earlier = send.copy(operation = ItemId("a", "earlier"))
        actions.record(earlier)
        a.replaceGoblin() // The old ID is still visible until the queued snapshot is consumed.
        assertEquals(Outcome.Rejected, manager.send(send))
        assertEquals(1, a.sends)
        assertEquals(0, a.messageCount)
        assertEquals(mapOf(earlier.operation to earlier), manager.unconfirmed.value)
    }

    @Test fun lostReplySurvivesRecreationAndEvictionWithoutReplay() = runTest {
        val first = start()
        a.dropNextReply = true
        assertEquals(Outcome.Unconfirmed, first.send(send))
        first.close()
        a.evictReceipts()
        val second = start()
        assertEquals(first.entries, second.entries)
        assertEquals(mapOf(send.operation to send), second.unconfirmed.value)
        assertEquals(2, a.subscriptions)
        assertEquals(2, b.subscriptions)
        assertEquals(send.body, second.live().conversations.single().messages.single().body)
        assertEquals(Outcome.DuplicateKey, second.send(send))
        assertEquals(Outcome.DuplicateKey, second.send(send.copy(body = "changed")))
        assertEquals(send, second.unconfirmed.value[send.operation])
        assertEquals(1, a.sends)
        a.restart()
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(1, a.sends)
        assertEquals(1, a.messageCount)
        assertEquals(send, second.unconfirmed.value[send.operation])
    }

    @Test fun identicalReplayOnlyWithKnownRetainedReceipt() = runTest {
        val manager = start()
        a.dropNextReply = true
        assertEquals(Outcome.Unconfirmed, manager.send(send))
        manager.close()
        val recovered = start().unconfirmed.value.getValue(send.operation)
        // Only the test controls retention. A real Client cannot prove this precondition.
        HostClient.connect(this, a.connect()).use {
            val params = MailboxSendParams(recovered.operation.remote, Field.Present(recovered.goblin.remote),
                recovered.body, kind = Field.Present(ThreadKind.HOST))
            val receipt = it.call(Host.MessagesSend, params)
            assertEquals("m1", receipt.id)
            assertEquals(123uL, receipt.createdAt)
            val error = assertFailsWith<RpcError> { it.call(Host.MessagesSend, params.copy(body = "different")) }
            assertEquals(-32009, error.code)
        }
        assertEquals(1, a.messageCount)
    }

    @Test fun knownRejectionsAndUnexpectedError() = runTest {
        val manager = start()
        for (code in listOf(-32602, -32004, -32009, -32010, -32603)) {
            a.sendError = code
            val action = send.copy(operation = ItemId("a", "key$code"))
            val result = manager.send(action)
            if (code == -32603) {
                assertEquals(Outcome.Unconfirmed, result)
                assertEquals(action, manager.unconfirmed.value[action.operation])
            } else {
                assertEquals(Outcome.Rejected, result)
                assertTrue(manager.unconfirmed.value.isEmpty())
            }
        }
    }

    @Test fun invalidHandshakeAndMalformedListRequireExplicitReconnect() = runTest {
        a.api = 2
        b.invalidList = true
        val manager = start()
        advanceTimeBy(120_000)
        assertEquals(Connection.Incompatible(Incompatibility.HANDSHAKE, 2u), manager.connections.value["a"])
        assertEquals(Connection.Incompatible(Incompatibility.INVALID_RESULT), manager.connections.value["b"])
        assertEquals(1, a.connections)
        assertEquals(1, b.connections)
    }

    @Test fun overflowingFrameLengthIsIncompatible() = runTest {
        var attempts = 0
        val manager = ConnectionManager(backgroundScope, servers, actions) { entry ->
            if (entry.id == "b") return@ConnectionManager b.connect()
            attempts++
            object : RpcStream by a.connect() {
                val header = "Content-Length: 9999999999999999999999\r\n\r\n".encodeToByteArray()
                var index = 0
                override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    buffer[offset] = header[index++]
                    return 1
                }
            }
        }
        advanceTimeBy(120_000)
        assertEquals(Connection.Incompatible(Incompatibility.FRAME_LIMIT), manager.connections.value["a"])
        assertEquals(1, attempts)
        manager.live("b")
    }

    @Test fun repeatedFailuresBackOffAndRemainIsolated() = runTest {
        a.listError = -32010
        var attempts = 0
        val manager = ConnectionManager(backgroundScope, servers, actions) { entry ->
            if (entry.id == "a") return@ConnectionManager a.connect()
            when (++attempts) {
                1 -> error("Unexpected adapter failure")
                2 -> throw java.io.IOException("Offline")
                else -> b.connect()
            }
        }
        advanceTimeBy(3001)
        assertEquals(3, attempts)
        manager.live("b")
        advanceTimeBy(56_999)
        assertEquals(6, a.connections)
        assertEquals(Connection.Offline, manager.connections.value["a"])
        manager.close()
        advanceTimeBy(120_000)
        assertEquals(6, a.connections)
    }

    @Test fun queuedSendRechecksSessionBeforeDispatch() = runTest {
        a.delayNext = "threads.list"
        val manager = start()
        val queued = async { manager.send(send) }
        runCurrent()
        a.replaceGoblin()
        runCurrent()
        a.releaseReply()
        assertEquals(Outcome.Rejected, queued.await())
        assertEquals(0, a.sends)
        assertTrue(manager.unconfirmed.value.isEmpty())
    }

    @Test fun queuedSendDoesNotRecordIfConnectionClosesBeforeWrite() = runTest {
        a.delayNext = "threads.list"
        val manager = start()
        manager.live()
        val queued = async { manager.send(send) }
        runCurrent()
        assertFalse(queued.isCompleted)
        assertTrue(manager.unconfirmed.value.isEmpty())
        a.disconnect()
        runCurrent()
        assertEquals(Outcome.Rejected, queued.await())
        assertEquals(0, a.sends)
        assertTrue(manager.unconfirmed.value.isEmpty())
    }

    @Test fun screenCancellationDoesNotCancelManagerOperation() = runTest {
        val manager = start()
        a.delayNext = "messages.send"
        var returnedToScreen = false
        val screen = async {
            manager.send(send)
            returnedToScreen = true
        }
        runCurrent()
        assertEquals(send, manager.unconfirmed.value[send.operation])
        screen.cancelAndJoin()
        assertFailsWith<CancellationException> { screen.await() }
        assertFalse(returnedToScreen)
        a.releaseReply()
        runCurrent()
        assertTrue(manager.unconfirmed.value.isEmpty())
        assertEquals(send.body, manager.live().conversations.single().messages.single().body)
        assertEquals(1, a.connections)
    }

    @Test fun lateReplyCannotResolveRecoveredAction() = runTest {
        val first = start()
        a.delayNext = "messages.send"
        val pending = async { first.send(send) }
        runCurrent()
        assertEquals(1, a.messageCount)
        assertEquals(send, actions.outstanding.value[send.operation])
        first.close()
        val second = start()
        a.releaseReply()
        runCurrent()
        assertEquals(Outcome.Unconfirmed, pending.await())
        assertEquals(send, second.unconfirmed.value[send.operation])
        assertEquals(1, second.live().conversations.size)
    }

    @Test fun acceptedReplySurvivesReconnectBeforeCallerResumes() = runTest {
        lateinit var manager: ConnectionManager
        var reconnectAfterReply = false
        var waitingForBody = false
        manager = ConnectionManager(backgroundScope, servers, actions) { entry ->
            val stream = hosts.getValue(entry.id).connect()
            object : RpcStream by stream {
                override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (entry.id == "a" && reconnectAfterReply) {
                        // The reader has completed the awaited reply and is starting the next frame.
                        reconnectAfterReply = false
                        manager.reconnect("a")
                    }
                    val count = stream.read(buffer, offset, length)
                    if (entry.id == "a" && waitingForBody && count > 1) {
                        waitingForBody = false
                        reconnectAfterReply = true
                    }
                    return count
                }
            }
        }
        runCurrent()
        a.delayNext = "messages.send"
        val pending = async { manager.send(send) }
        runCurrent()
        // Arm on the read after the delayed reply body, before dispatch resumes.
        waitingForBody = true
        a.releaseReply()
        runCurrent()
        assertEquals(Outcome.Accepted(ItemId("a", "m1")), pending.await())
        assertTrue(manager.unconfirmed.value.isEmpty())
        assertEquals(2, a.connections)
    }

    @Test fun snapshotsStayLiveWhileMailboxIsBlockedAndBurstIsConflated() = runTest {
        a.delayNext = "threads.list"
        val manager = start()
        assertEquals("s1", manager.live().goblins.single().id.remote)
        HostClient.connect(this, a.connect()).use {
            it.call(Host.MessagesSend, MailboxSendParams("other", Field.Present("s1"), "new",
                kind = Field.Present(ThreadKind.HOST)))
        }
        a.burst(50)
        a.replaceGoblin()
        runCurrent()
        assertEquals("s2", manager.live().goblins.single().id.remote)
        assertEquals(1, a.lists)
        a.releaseReply()
        runCurrent()
        assertEquals("new", manager.live().conversations.single().messages.single().body)
        assertEquals(3, a.lists) // stale empty page, latest page and end cursor
        assertEquals(1, a.subscriptions)
        a.restart(clearMailbox = true)
        runCurrent()
        advanceTimeBy(1000)
        runCurrent()
        assertEquals("i2", manager.live().instance)
        assertTrue(manager.live().conversations.isEmpty())
        assertEquals(4, a.lists)
    }

    @Test fun everyRefreshMakesProgressDuringContinuousChanges() = runTest {
        a.delayNext = "threads.list"
        val manager = start()
        assertEquals(MailboxFreshness.LOADING, manager.live().mailbox)
        a.releaseReply()
        runCurrent()
        assertEquals(MailboxFreshness.CURRENT, manager.live().mailbox)
        assertTrue(manager.live().conversations.isEmpty())

        assertIs<Outcome.Accepted>(manager.send(send))
        runCurrent()
        val initial = manager.live().conversations.single()
        val observations = mutableListOf<Connection.Live>()
        val observer = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.connections.collect { (it["a"] as? Connection.Live)?.let(observations::add) }
        }
        HostClient.connect(this, a.connect()).use { other ->
            suspend fun change(index: Int, status: ThreadStatus) {
                other.call(Host.ThreadsSetStatus, ThreadStatusParams("change$index", initial.id.remote, status))
                runCurrent()
            }
            a.delayNext = "messages.list"
            change(0, ThreadStatus.BLOCKING)
            assertEquals(initial, manager.live().conversations.single())
            assertEquals(MailboxFreshness.STALE, manager.live().mailbox)
            var inFlight = ThreadStatus.BLOCKING
            repeat(6) { index ->
                val next = if (inFlight == ThreadStatus.BLOCKING) ThreadStatus.RESOLVED else ThreadStatus.BLOCKING
                change(index + 1, next)
                a.burst(10)
                runCurrent()
                a.delayNext = "messages.list"
                a.releaseReply()
                runCurrent()
                val live = manager.live()
                assertEquals(inFlight.wire, live.conversations.single().status)
                assertEquals(MailboxFreshness.STALE, live.mailbox)
                inFlight = next
            }
            a.releaseReply()
            runCurrent()
            assertEquals(inFlight.wire, manager.live().conversations.single().status)
            assertEquals(MailboxFreshness.CURRENT, manager.live().mailbox)
        }
        observer.cancel()
        assertTrue(observations.isNotEmpty())
        assertTrue(observations.all { it.conversations.single().id == initial.id })
        assertEquals(1, a.subscriptions)
    }

    @Test fun postSubscribeDisconnectsBackOffUntilMailboxRefreshSucceeds() = runTest {
        a.disconnectOnList = true
        val manager = start()
        for ((index, delay) in listOf(1000L, 2000L, 4000L).withIndex()) {
            assertEquals(Connection.Offline, manager.connections.value["a"])
            advanceTimeBy(delay)
            // Tasks exactly at the deadline wait for runCurrent.
            assertEquals(index + 1, a.subscriptions)
            assertEquals(index + 1, a.lists)
            if (index == 2) a.disconnectOnList = false
            runCurrent()
            assertEquals(index + 2, a.subscriptions)
        }
        assertEquals(MailboxFreshness.CURRENT, manager.live().mailbox)
        a.disconnect()
        runCurrent()
        advanceTimeBy(1000)
        assertEquals(4, a.subscriptions)
        runCurrent()
        assertEquals(5, a.subscriptions)
        assertEquals(MailboxFreshness.CURRENT, manager.live().mailbox)
        assertEquals(1, b.subscriptions)
    }

    @Test fun nonAdvancingCursorStopsAutomaticReconnect() = runTest {
        val manager = start()
        a.stuckCursor = true
        assertIs<Outcome.Accepted>(manager.send(send))
        runCurrent()
        advanceTimeBy(120_000)
        assertEquals(Connection.Incompatible(Incompatibility.INVALID_RESULT), manager.connections.value["a"])
        assertEquals(1, a.subscriptions)
        manager.live("b")
    }

    @Test fun invalidInitialAndChangedSnapshotsHaveTheirOwnReason() = runTest {
        a.invalidSnapshot = true
        val manager = start()
        b.invalidSnapshot = true
        b.burst(1)
        runCurrent()
        advanceTimeBy(60_000)
        for ((id, host) in hosts) {
            assertEquals(Connection.Incompatible(Incompatibility.INVALID_SNAPSHOT), manager.connections.value[id])
            assertEquals(1, host.connections)
        }
    }

    @Test fun completedOperationKeyAlsoRefusedLocally() = runTest {
        val manager = start()
        assertIs<Outcome.Accepted>(manager.send(send))
        assertEquals(Outcome.DuplicateKey, manager.send(send))
        a.replaceGoblin()
        runCurrent()
        assertEquals("s2", manager.live().goblins.single().id.remote)
        assertEquals(Outcome.DuplicateKey, manager.send(send))
        val unused = send.copy(operation = ItemId("a", "unused"))
        assertEquals(Outcome.Rejected, manager.send(unused))
        assertFalse(actions.hasUsed(unused.operation))
        assertEquals(1, a.sends)
        assertTrue(manager.unconfirmed.value.isEmpty())
    }

    @Test fun editedAndRemovedEntriesRetireOnlyTheirOwnConnection() = runTest {
        start().use { manager ->
            val other = manager.live("b")
            val changed = manager.entries.first().copy(user = "new")
            manager.replace(listOf(changed, manager.entries.last()))
            assertIs<Connection.Connecting>(manager.connections.value["a"])
            runCurrent()
            assertEquals(2, a.connections)
            assertEquals(1, b.connections)
            manager.replace(manager.entries.takeLast(1))
            a.restart()
            runCurrent()
            assertEquals(mapOf("b" to other), manager.connections.value)
            assertEquals(1, manager.overview().connected.size)
        }
    }

    @Test fun duplicateNameOrKeyIsIndependentOfAccount() {
        val saved = ServerEntry("a", "desk", "alice", "pin")
        val entries = listOf(saved)
        assertEquals(saved, entries.duplicate(ServerEntry("b", "DESK.", "bob")))
        assertEquals(saved, entries.duplicate(ServerEntry("b", "alias", "bob", "pin")))
        assertNull(entries.duplicate(saved.copy(user = "bob")))
        assertNull(entries.duplicate(ServerEntry("b", "other", "alice", "other-pin")))
    }

    @Test fun signInRequiresExplicitRetryWithoutDisturbingLiveHost() = runTest {
        var denied = true
        ConnectionManager(backgroundScope, servers, actions) {
            if (it.id == "a" && denied) throw ConnectionFailure(Connection.SignInFailed)
            hosts.getValue(it.id).connect()
        }.use { manager ->
            runCurrent()
            assertEquals(Connection.SignInFailed, manager.connections.value["a"])
            denied = false
            manager.retryDisconnected(RetryTrigger.FOREGROUND)
            advanceTimeBy(120_000)
            assertEquals(Connection.SignInFailed, manager.connections.value["a"])
            manager.reconnect("a")
            runCurrent()
            assertEquals(2, manager.overview().connected.size)
            assertEquals(1, b.connections)
        }
    }

    @Test fun restoredSignInPauseSurvivesNetworkChangeAndUnrelatedEdits() = runTest {
        ConnectionManager(backgroundScope, ServerStore { emptyList() }, actions) {
            hosts.getValue(it.id).connect()
        }.use { manager ->
            manager.replace(servers.entries(), setOf("a"))
            runCurrent()
            manager.retryDisconnected(RetryTrigger.NETWORK_CHANGED)
            manager.retryDisconnected(RetryTrigger.NETWORK_CHANGED)
            runCurrent()
            assertEquals(2, b.connections)
            manager.replace(servers.entries().take(1))
            assertEquals(Connection.SignInFailed, manager.connections.value["a"])
            assertEquals(0, a.connections)
            manager.reconnect("a")
            runCurrent()
            manager.live()
        }
    }

    @Test fun initializationDropRetriesAndRemovedHostsStayGone() = runTest {
        var attempts = 0
        ConnectionManager(backgroundScope, ServerStore { servers.entries().take(1) }, actions) {
            if (++attempts == 1) object : RpcStream {
                override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    throw java.net.SocketException("reset")
                override suspend fun write(bytes: ByteArray) = Unit
                override fun close() = Unit
            } else a.connect()
        }.use { manager ->
            runCurrent()
            assertEquals(Connection.Offline, manager.connections.value["a"])
            advanceTimeBy(1001)
            manager.live()
            a.disconnect()
            runCurrent()
            assertTrue(manager.overview().goblins.isEmpty())
            manager.replace(emptyList())
            advanceTimeBy(120_000)
            assertTrue(manager.connections.value.isEmpty())
            assertEquals(2, attempts)
        }
    }

    @Test fun networkCallbacksDoNotRestartAnInFlightBackgroundSignIn() = runTest {
        var attempts = 0
        val gate = CompletableDeferred<Unit>()
        ConnectionManager(backgroundScope, ServerStore { servers.entries().take(1) }, actions) {
            if (++attempts == 1) throw java.io.IOException()
            gate.await()
            throw ConnectionFailure(Connection.SignInFailed)
        }.use { manager ->
            advanceTimeBy(1001)
            manager.retryDisconnected(RetryTrigger.FOREGROUND)
            manager.retryDisconnected(RetryTrigger.NETWORK_CHANGED)
            gate.complete(Unit)
            runCurrent()
            assertEquals(2, attempts)
            assertEquals(Connection.SignInFailed, manager.connections.value["a"])
        }
    }

    @Test fun foregroundRechecksMissingAndIncompatibleOnceWithoutNetworkCallbackLoops() = runTest {
        var missing = true
        var attempts = 0
        b.api = 2
        ConnectionManager(backgroundScope, servers, actions) { entry ->
            if (entry.id == "b") return@ConnectionManager b.connect()
            attempts++
            if (missing) throw ConnectionFailure(Connection.NoServer)
            a.connect()
        }.use { manager ->
            runCurrent()
            assertEquals(Connection.NoServer, manager.connections.value["a"])
            assertIs<Connection.Incompatible>(manager.connections.value["b"])
            manager.retryDisconnected(RetryTrigger.INITIAL_NETWORK)
            manager.retryDisconnected(RetryTrigger.NETWORK_CHANGED)
            advanceTimeBy(120_000)
            assertEquals(1, attempts)
            assertEquals(1, b.connections)

            manager.retryDisconnected(RetryTrigger.FOREGROUND)
            manager.retryDisconnected(RetryTrigger.FOREGROUND) // already connecting
            advanceTimeBy(120_000)
            assertEquals(2, attempts)
            assertEquals(2, b.connections)
            missing = false
            b.api = 1
            manager.retryDisconnected(RetryTrigger.FOREGROUND)
            runCurrent()
            assertEquals(2, manager.overview().connected.size)
            assertEquals(3, attempts)
            assertEquals(3, b.connections)
        }
    }

    @Test fun automaticTriggersNeverBypassTrustOrSignIn() = runTest {
        val blocked = listOf(Connection.SignInFailed, Connection.KeyChanged, Connection.Verify("pin", "ssh-ed25519"))
        val entries = blocked.indices.map { ServerEntry(it.toString(), "host-$it", "dev") }
        var opens = 0
        ConnectionManager(backgroundScope, ServerStore { entries }, actions) {
            opens++
            throw ConnectionFailure(blocked[it.id.toInt()])
        }.use { manager ->
            runCurrent()
            for (trigger in RetryTrigger.entries) {
                manager.retryDisconnected(trigger)
                runCurrent()
            }
            assertEquals(blocked.size, opens)
            assertEquals(blocked, entries.map { manager.connections.value[it.id] })
        }
    }
}
