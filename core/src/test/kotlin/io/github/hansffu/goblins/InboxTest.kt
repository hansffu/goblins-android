package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.test.*

class InboxTest {
    private var now = 2_000_000uL
    private val fake = FakeServer { now }.apply { seedOverview(true) }
    private val store = MemoryActions()
    private fun TestScope.start() = ConnectionManager(backgroundScope,
        ServerStore { listOf(ServerEntry("d", "desktop", "dev")) }, store) { fake.connect() }
        .also { testScheduler.runCurrent() }

    @Test fun readNewQuestionReplyAndReopen() = runTest {
        val manager = start()
        val first = manager.overview().waiting.first()
        assertEquals(listOf("c1", "p3", "c2"), manager.overview().waiting.map { it.id.remote })
        manager.markRead("i1", first.conversation!!)
        testScheduler.runCurrent()
        assertFalse(manager.overview().waiting.first().conversation!!.unread)
        fake.askAgain()
        testScheduler.runCurrent()
        val next = manager.overview().waiting.first()
        assertEquals(1, next.conversation!!.earlier)
        assertEquals(Outcome.Rejected, manager.act("i1", first, "SQLite"))
        assertEquals(0, fake.sends)
        assertIs<Outcome.Accepted>(manager.act("i1", next, "Yes"))
        testScheduler.runCurrent()
        assertEquals(2, manager.overview().waiting.size)
        assertEquals("Yes", manager.overview().done.single().answer)
        assertEquals(first.id, manager.overview().answered.single().id)
        fake.askAgain()
        testScheduler.runCurrent()
        assertTrue(manager.overview().answered.isEmpty())
        assertIs<Outcome.Accepted>(manager.act("i1", manager.overview().waiting.first(), "No"))
        testScheduler.runCurrent()
        assertEquals(2, manager.overview().done.size)
        manager.close()
    }

    @Test fun secondClientDecisionAndStaleTarget() = runTest {
        val phone = start()
        val other = start()
        val item = phone.overview().waiting.single { it.request != null }
        assertEquals(Outcome.Rejected, phone.act("old", item, approve = true))
        assertIs<Outcome.Accepted>(other.act("i1", item, approve = false))
        testScheduler.runCurrent()
        assertEquals(Outcome.Rejected, phone.act("i1", item, approve = true))
        assertEquals("Denied", phone.overview().done.single().answer)
        fake.changeDesktop()
        testScheduler.runCurrent()
        assertEquals(1, phone.overview().waiting.size)
        phone.close()
        other.close()
    }

    @Test fun commandRequiresReviewAndDecisionEvidenceSettlesLostReceipt() = runTest {
        val remote = FakeServer { 2_000_000uL }.apply { seedOverview(false) }
        val manager = ConnectionManager(backgroundScope, ServerStore {
            listOf(ServerEntry("d", "desktop", "dev"), ServerEntry("l", "lab", "dev"))
        }, store) { if (it.id == "d") fake.connect() else remote.connect() }
        testScheduler.runCurrent()
        val queue = manager.overview().waiting
        assertEquals(listOf("c1", "p3", "c2", "c1", "p2"), queue.map { it.id.remote })
        assertEquals(Outcome.Rejected, manager.act("i1", queue.last(), approve = true))
        fake.dropNextReply = true
        assertEquals(Outcome.Unconfirmed, manager.act("i1", queue[1], approve = true))
        manager.reconnect("d")
        testScheduler.runCurrent()
        assertTrue(manager.unconfirmed.value.isEmpty())
        assertEquals("Approved", manager.overview().done.single().answer)
        manager.close()
    }

    @Test fun lostReplyIsNeverReplayed() = runTest {
        val manager = start()
        val item = manager.overview().waiting.first()
        fake.dropNextReply = true
        assertEquals(Outcome.Unconfirmed, manager.act("i1", item, "SQLite"))
        manager.close()
        val recovered = start()
        assertTrue(item.matches(recovered.unconfirmed.value.values.single()))
        assertEquals(Outcome.Rejected, recovered.act("i1", item, "SQLite"))
        assertEquals(1, fake.sends)
        assertEquals(1, recovered.overview().answered.size)
        assertTrue(recovered.overview().answered.single().matches(store.outstanding.value.values.single()))
        fake.askAgain()
        testScheduler.runCurrent()
        val newQuestion = recovered.overview().waiting.first()
        assertTrue(store.outstanding.value.isEmpty())
        assertIs<Outcome.Accepted>(recovered.act("i1", newQuestion, "Yes"))
        assertEquals(2, fake.sends)
        recovered.close()
    }

    @Test fun unknownReplyStaysOnItsParentThroughReconnectAndMissingHistory() = runTest {
        val manager = start()
        val item = manager.overview().waiting.first()
        fake.sendError = -32603
        assertEquals(Outcome.Unconfirmed, manager.act("i1", item, "SQLite"))
        manager.reconnect("d")
        testScheduler.runCurrent()
        val pending = store.outstanding.value.values.single()
        assertTrue(item.matches(pending))
        assertEquals(Outcome.Rejected, manager.act("i1", item, "SQLite"))
        fake.restart(clearMailbox = true)
        manager.reconnect("d")
        testScheduler.runCurrent()
        assertEquals(pending, store.outstanding.value.values.single())
        assertEquals(1, fake.sends)
        manager.close()
    }

    @Test fun statusOnlyReblockCountsAgainWithoutShowingOldHumanReplyAsAnAnswer() = runTest {
        val manager = start()
        val first = manager.overview().waiting.first()
        assertIs<Outcome.Accepted>(manager.act("i1", first, "SQLite"))
        testScheduler.runCurrent()
        assertEquals(1, manager.overview().answered.size)
        now++
        fake.setBlocking("c1", false)
        testScheduler.runCurrent()
        assertEquals(2, manager.overview().waiting.size)
        now++
        fake.setBlocking("c1", true)
        testScheduler.runCurrent()
        val overview = manager.overview()
        assertEquals(3, overview.waiting.size)
        assertTrue(overview.answered.isEmpty())
        val reblocked = overview.waiting.last()
        assertEquals(first.id, reblocked.id)
        assertTrue(overview.home.raids.single().projects.flatMap { it.rows }.single { it.goblin == first.goblin }.question)
        assertEquals(Outcome.Rejected, manager.act("i1", reblocked, "SQLite"))
        manager.close()
    }

    @Test fun malformedPreviewsOnlyDisableAffectedQuickActions() = runTest {
        val server = FakeServer().apply { seedOverview(false); malformedPreviews() }
        val manager = ConnectionManager(backgroundScope, ServerStore {
            listOf(ServerEntry("l", "lab", "dev"))
        }, store) { server.connect() }
        testScheduler.runCurrent()
        val items = manager.overview().waiting
        assertEquals(3, items.size)
        for (item in items.filter { it.request != null }) {
            assertEquals("", item.request!!.detail)
            assertFalse(item.request!!.quick)
            assertEquals(Outcome.Rejected, manager.act("i1", item, approve = true))
        }
        manager.close()
    }

    @Test fun doneOmitsChatAndKeepsStructuredQuestionsAndBlockingReplies() = runTest {
        val manager = start()
        val live = manager.connections.value.getValue("d") as Connection.Live
        val thread = live.conversations.first()
        fun done(question: Boolean, blocking: Boolean): List<Done> {
            val incoming = thread.messages.first().copy(question = question, blocking = blocking)
            val reply = Message(ItemId("d", "reply"), "Human reply", true, parent = incoming.id.remote)
            val history = thread.copy(status = "open", messages = listOf(incoming, reply))
            return Overview(manager.entries, mapOf("d" to live.copy(conversations = listOf(history)))).done
        }
        assertTrue(done(false, false).isEmpty())
        assertEquals(1, done(true, false).size)
        assertEquals(1, done(false, true).size)
        manager.close()
    }
}
