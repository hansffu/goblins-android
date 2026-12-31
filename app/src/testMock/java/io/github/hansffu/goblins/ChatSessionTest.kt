@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.hansffu.goblins

import androidx.compose.ui.text.TextRange
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.chat.*
import io.github.hansffu.goblins.conversation.TerminalPage
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.SessionState
import io.github.hansffu.goblins.sync.*
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import kotlin.test.*

class ChatSessionTest {
    private suspend fun waitFor(condition: () -> Boolean) {
        while (!condition()) delay(10)
    }

    private val clock = TestCoroutineScheduler()
    private var sleep = 0L
    @Volatile private var service = false
    private val lifetime = ConnectionLifetime({ service = true }, { service = false })

    private fun withLiveChat(
        wrap: (TerminalTransport) -> TerminalTransport = { it },
        test: suspend (ChatSession, FakeServer, () -> Boolean?) -> Unit,
    ) = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher(clock))
        try {
            withTimeout(10_000) {
                val server = FakeServer().apply { seedOverview(true, chat = true) }
                val store = ServerStore { listOf(ServerEntry("desk", "desk", "dev")) }
                ConnectionManager(this, store, MemoryActions()) { wrap(MockTransport(server)) }.use { manager ->
                    val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                    val page = TerminalPage("desk", live.instance, "s4", live.connectionId, false, acp = true)
                    val session = ChatSession(manager, page, false, lifetime = lifetime) { clock.currentTime + sleep }
                    fun attached() = (manager.connections.value["desk"] as? Connection.Live)
                        ?.goblins?.single { it.id.remote == page.goblin }?.terminalAttached
                    try {
                        session.foreground(true)
                        waitFor { session.screen.enabled && attached() == true }
                        test(session, server, ::attached)
                    } finally {
                        session.viewModelScope.cancel()
                        session.viewModelScope.coroutineContext.job.join()
                    }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun pickerKeepsDraftUntilDeadlineAndIgnoresLateResult() = withLiveChat { session, server, _ ->
        val client = session.viewer
        session.edit("photo")
        session.startPicker()
        session.foreground(false)
        clock.advanceTimeBy(15_000)
        assertTrue(session.finishPicker())
        session.foreground(true)
        assertSame(client, session.viewer)
        assertEquals("photo", session.input)
        assertEquals(1, server.terminalAttachments)
        session.startPicker()
        session.foreground(false)
        sleep += 300_000
        assertFalse(session.finishPicker())
        session.foreground(true)
        waitFor { session.screen.enabled }
        assertEquals("", session.input)
        assertEquals(2, server.terminalAttachments)
        session.foreground(false)
        assertEquals(TerminalStatus.Background, session.status)
    }

    @Test fun attachmentOnlyQueueRetryEditReadAndRemove() = withLiveChat { session, _, _ ->
        val bytes = ByteArray(130_000) { it.toByte() }
        var fail = true
        val item = Attachment("Photo") {
            if (fail) error("Unreadable")
            PreparedFile(bytes, "jpg")
        }
        session.edit("waiting")
        session.add(item)
        waitFor { item.error != null }
        assertFalse(session.draft.ready)
        session.viewer!!.submit()
        assertEquals("waiting", session.input)
        assertTrue(session.screen.actions.isEmpty())
        fail = false
        session.upload(item)
        waitFor { session.draft.ready }
        val path = checkNotNull(item.path)
        assertTrue(uploadPath.matches(path))
        assertEquals(1f, item.progress)
        session.target!!.openImage().use { channel ->
            channel.output.write("$path\n".encodeToByteArray())
            assertContentEquals(bytes, channel.input.readBytes())
        }
        session.edit("")
        session.viewer!!.submit()
        waitFor { session.screen.agent?.queue?.size == 2 && session.draft.files.isEmpty() }
        val queued = session.screen.agent!!.queue.last()
        assertEquals("@$path", queued.text)
        session.viewer!!.remove(queued, true)
        waitFor { session.draft.files.size == 1 && session.screen.enabled }
        assertEquals(path, session.draft.files.single().path)
        assertTrue(session.input.isEmpty())
        session.draft.remove(session.draft.files.single())
        assertFalse(session.draft.ready)
        session.draft.append(listOf("@$path"))
        session.viewer!!.submit()
        waitFor { session.screen.agent?.queue?.size == 2 && session.screen.enabled }
        session.viewer!!.steer()
        waitFor { session.screen.agent?.queue?.isEmpty() == true && session.screen.enabled }
        val body = session.screen.turns.last().blocks.first().text
        assertEquals(listOf(path), body.attachments().second)
        session.draft.append(listOf("@$path"))
        session.detach()
        assertTrue(session.draft.files.isEmpty())
    }

    @Test fun uploadRejectsAReplacedHostAndUnsuccessfulExit() {
        withLiveChat(wrap = { transport ->
            object : TerminalTransport by transport {
                override fun openUpload(session: String, instance: String, name: String, spec: Upload): TerminalChannel {
                    assertEquals("s4", session)
                    assertEquals("i1", instance)
                    assertEquals("docs-writer", name)
                    return object : TerminalChannel by transport.openUpload(session, instance, name, spec) {
                        override val exitStatus = 1
                    }
                }
            }
        }) { session, server, _ ->
            val endpoint = session.target!!
            assertFailsWith<IllegalStateException> { endpoint.upload(byteArrayOf(0, -1), "bin") {} }
            server.restart()
            waitFor { session.status == TerminalStatus.Lost || session.status == TerminalStatus.Restarted }
            assertFailsWith<IllegalStateException> { endpoint.openUpload(Upload(10, "bin")) }
        }
    }

    @Test fun chatServiceLastsThroughChannelTeardown() {
        val closing = CountDownLatch(1)
        val release = CountDownLatch(1)
        withLiveChat(wrap = { transport ->
            object : TerminalTransport by transport {
                override fun attachChat(session: String, instance: String): TerminalChannel {
                    val channel = transport.attachChat(session, instance)
                    return object : TerminalChannel by channel {
                        override fun abort() {
                            closing.countDown()
                            release.await(5, TimeUnit.SECONDS)
                            channel.abort()
                        }
                    }
                }
            }
        }) { session, _, _ ->
            assertTrue(service)
            assertFalse(lifetime.keepConnected.value)
            session.foreground(false, screenOff = true)
            clock.advanceTimeBy(300_001)
            try {
                waitFor { closing.count == 0L }
                assertTrue(service)
            } finally {
                release.countDown()
            }
            waitFor { !service }
        }
    }

    @Test fun keepConnectedAndChatHaveIndependentLifetimes() {
        lifetime.keep(true)
        lifetime.chat().use { assertTrue(service) }
        assertTrue(service)
        assertTrue(lifetime.keepConnected.value)
        lifetime.chat().use {
            lifetime.keep(false)
            assertFalse(lifetime.keepConnected.value)
            assertTrue(service)
        }
        assertFalse(service)
    }

    @Test fun returnRetriesOneEmptyStreamButDoesNotTreatOpenFailureAsTaken() {
        val opens = AtomicInteger()
        withLiveChat(wrap = { transport ->
            object : TerminalTransport by transport {
                override fun attachChat(session: String, instance: String): TerminalChannel = when (opens.incrementAndGet()) {
                    2 -> object : TerminalChannel {
                        override val input = byteArrayOf().inputStream()
                        override val output = ByteArrayOutputStream()
                        override val exitStatus = 1
                        override fun close() = Unit
                    }
                    4 -> error("SSH open failed")
                    else -> transport.attachChat(session, instance)
                }
            }
        }) { session, server, attached ->
            session.foreground(false)
            waitFor { attached() == false && !service }
            session.foreground(true)
            waitFor { opens.get() == 2 && session.viewer == null }
            server.endTerminalBeforeNotification("s4", SessionState.RUNNING, null)
            waitFor {
                clock.advanceTimeBy(251)
                session.screen.enabled
            }
            assertEquals(3, opens.get())
            session.foreground(false)
            waitFor { attached() == false && !service }
            server.setTerminalAttached("s4", true)
            waitFor { attached() == true }
            server.endTerminalBeforeNotification("s4", SessionState.RUNNING, null)
            session.foreground(true)
            clock.advanceTimeBy(5_001)
            waitFor { session.status == TerminalStatus.Lost }
            assertEquals(4, opens.get())
            assertFalse(session.retryBusy)
        }
    }

    @Test fun screenOffKeepsOneViewerUntilFiveElapsedMinutes() = withLiveChat { session, server, attached ->
        val viewer = session.viewer
        session.edit("draft")
        session.answers["form"] = Answer(open = true)
        session.foreground(false, screenOff = true)
        clock.advanceTimeBy(299_999)
        session.foreground(true)
        clock.advanceTimeBy(2)
        assertSame(viewer, session.viewer)
        assertEquals(1, server.terminalAttachments)
        assertEquals("draft", session.input)
        assertTrue(session.answers.getValue("form").open)

        session.foreground(false, screenOff = true)
        clock.advanceTimeBy(300_000)
        clock.runCurrent()
        assertEquals(TerminalStatus.Background, session.status)
        assertEquals("", session.input)
        assertTrue(session.answers.isEmpty())
        waitFor { attached() == false }
        session.foreground(true)
        waitFor { session.screen.enabled }
        assertEquals(2, server.terminalAttachments)
    }

    @Test fun sleepCountsEvenWhenTheTimerDidNotRun() = withLiveChat { session, server, attached ->
        session.edit("late")
        session.foreground(false, screenOff = true)
        sleep += 300_000
        session.foreground(true)
        waitFor { session.screen.enabled && attached() == true }
        assertEquals(2, server.terminalAttachments)
        assertEquals("", session.input)

        session.foreground(false, screenOff = true)
        session.detach()
        waitFor { attached() == false }
        clock.advanceTimeBy(300_001)
        session.foreground(true)
        assertEquals(TerminalStatus.Cancelled, session.status)
        assertEquals(2, server.terminalAttachments)
    }

    @Test fun returnChecksStaleAttachmentWithoutTakingAnotherViewer() = withLiveChat { session, server, attached ->
        session.foreground(false)
        assertEquals(TerminalStatus.Background, session.status)
        waitFor { attached() == false && !service }
        server.setTerminalAttached("s4", true)
        waitFor { attached() == true }
        // sessions.get sees the release before the subscription does.
        server.endTerminalBeforeNotification("s4", SessionState.RUNNING, null)
        session.foreground(true)
        clock.advanceTimeBy(5_001)
        waitFor { session.screen.enabled }
        assertEquals(3, server.terminalAttachments)

        session.foreground(false, screenOff = true)
        clock.advanceTimeBy(300_001)
        waitFor { attached() == false && !service }
        server.setTerminalAttached("s4", true)
        waitFor { attached() == true }
        session.foreground(true)
        clock.advanceTimeBy(5_001)
        waitFor { session.status == TerminalStatus.TakenWhileAway }
        assertEquals(true, attached())
        assertEquals(4, server.terminalAttachments)
    }

    @Test fun pinnedChatSurvivesLossAndDiscardsOnlyOnLeave() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            withTimeout(10_000) {
                val server = FakeServer().apply { seedOverview(true, chat = true) }
                val store = ServerStore { listOf(ServerEntry("desk", "desk", "dev")) }
                val chat = MockChat()
                ConnectionManager(this, store, MemoryActions()) { MockTransport(server, chat) }.use { manager ->
                    val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                    val page = TerminalPage("desk", live.instance, "s4", live.connectionId, false, acp = true)
                    val id = ItemId(page.entry, page.goblin)
                    assertNull(manager.terminal(id, page.instance))
                    assertNull(manager.terminal(id, "different", acp = true))
                    assertNull(manager.terminal(id.copy(remote = "s2"), live.instance, acp = true))
                    val stale = ChatSession(manager, page.copy(connection = -1, takeover = true), false)
                    stale.foreground(true)
                    assertEquals(TerminalStatus.Lost, stale.status)
                    assertEquals(0, server.terminalAttachments)
                    stale.viewModelScope.cancel()
                    val session = ChatSession(manager, page, false)
                    try {
                        session.foreground(true)
                        waitFor { session.screen.enabled }
                        session.viewer!!.visible("work", true)
                        waitFor { session.screen.groups["work"]?.latest != null }
                        assertEquals(2, session.screen.groups["work"]?.latest?.blocks?.size)
                        session.edit("/re")
                        val suggestions = session.screen.suggestions(session.input)
                        assertEquals("review", suggestions.first().name)
                        session.complete(suggestions[1])
                        assertEquals("/refactor ", session.input)
                        assertEquals(TextRange(session.input.length), session.composer.selection)
                        assertTrue(session.screen.enabled)
                        assertTrue(session.screen.suggestions(session.input).isEmpty())
                        session.complete(suggestions.first())
                        assertEquals("/refactor ", session.input)
                        assertEquals(1, session.screen.agent!!.queue.size)
                        session.edit("more")
                        session.viewer!!.submit()
                        waitFor { session.screen.agent?.queue?.size == 2 }
                        assertEquals("", session.input)
                        session.edit("/disconnect")
                        session.viewer!!.submit()
                        waitFor { session.status == TerminalStatus.Lost }
                        assertFalse(session.screen.enabled)
                        assertEquals("/disconnect", session.input)
                        assertEquals(2, session.screen.agent!!.queue.size)
                        fun attached() = (manager.connections.value["desk"] as? Connection.Live)
                            ?.goblins?.single { it.id == id }?.terminalAttached
                        waitFor { attached() == false }
                        server.setTerminalAttached("s4", true)
                        waitFor { attached() == true }
                        session.retry()
                        waitFor { session.retryBusy }
                        session.resolveRetry(false)
                        assertEquals(TerminalStatus.Lost, session.status)
                        assertEquals("/disconnect", session.input)
                        assertEquals(2, session.screen.agent!!.queue.size)
                        assertTrue(attached() == true)
                        session.retry()
                        waitFor { session.retryBusy }
                        session.resolveRetry(true)
                        waitFor { session.screen.enabled }
                        assertEquals("/disconnect", session.input)
                        assertEquals(2, session.screen.agent!!.queue.size)
                        session.foreground(false)
                        assertEquals("", session.input)
                        session.foreground(true)
                        waitFor { session.screen.enabled }
                        assertEquals(2, session.screen.agent!!.queue.size)
                        session.detach()
                        assertEquals(TerminalStatus.Cancelled, session.status)
                    } finally {
                        session.viewModelScope.cancel()
                    }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun onlyStaticShellSyntaxAndPinnedIdsReachSsh() {
        val attach = chatCommand("abc-s4", "abc")
        assertTrue("GOBLINS_NEW_TERMINAL=1 goblins attach abc-s4 --instance abc" in attach)
        assertFalse("--snapshot" in attach || "--size" in attach)
        assertTrue("exec --instance abc --session abc-s4 docs-writer -- " in imageCommand("abc-s4", "abc", "docs-writer"))
        for (argument in listOf("a;echo bad", "--help", "x\ny", "$(pwd)", "")) {
            assertFails { chatCommand(argument, "abc") }
            assertFails { imageCommand("s4", "abc", argument) }
        }
    }
}
