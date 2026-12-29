package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import java.time.Instant
import java.time.ZoneId
import kotlin.test.*
import kotlinx.coroutines.test.*

class InboxTest {
    @Test fun inboxSectionsKeepMatchingIdsOnDifferentHostsSeparate() {
        fun host(entry: String, offset: Long): Connection.Live {
            fun id(remote: String) = ItemId(entry, remote)
            val goblin = Goblin(id("g"), "dev", "", null, null, null, null, false)
            val waiting = Conversation(id("c"), goblin.id, "blocking", emptyList(), "", changedAt = 10 + offset)
            val message = Message(id("m"), "Update", false, createdAt = 100 - offset)
            val chat = Conversation(id("chat"), goblin.id, "open", listOf(message), "", changedAt = offset)
            val request = HostRequest(id("p"), goblin.id, "pending", RequestKind.PORT, createdAt = 15 + offset)
            return Connection.Live("instance-$entry", listOf(goblin), listOf(request), listOf(waiting, chat),
                MailboxFreshness.CURRENT)
        }
        val entries = listOf("a", "b", "offline").map { ServerEntry(it, it, "dev") }
        val a = host("a", 10)
        val b = host("b", 0)
        fun overview(first: Connection.Live) = Overview(entries,
            mapOf("a" to first, "b" to b, "offline" to Connection.Offline))
        val state = overview(a)
        val inbox = state.inbox
        assertSame(state.waiting, inbox.needsYou)
        assertEquals(listOf(ItemId("b", "c"), ItemId("b", "p"), ItemId("a", "c"), ItemId("a", "p")),
            inbox.needsYou.map { it.id })
        assertEquals(listOf("b", "a"), inbox.requests.map { it.id.entry })
        assertEquals(listOf("b", "a"), inbox.waitingForAnswer.map { it.id.entry })
        assertEquals(listOf(ItemId("b", "chat"), ItemId("a", "chat")), inbox.openConversations.map { it.id })
        assertEquals(6, inbox.allCount)
        assertEquals(4, inbox.conversationCount)

        val reply = Message(ItemId("a", "reply"), "Yes", true, createdAt = 120)
        val answered = a.conversations.first().copy(messages = listOf(reply))
        fun withThread(thread: Conversation) = overview(a.copy(conversations = listOf(thread, a.conversations.last())))
        val updated = withThread(answered)
        val open = updated.inbox
        assertEquals(ItemId("b", "c"), open.waitingForAnswer.single().id)
        assertEquals(3, open.needsYou.size)
        assertEquals(listOf(answered.id, ItemId("b", "chat"), ItemId("a", "chat")), open.openConversations.map { it.id })
        assertEquals("instance-a", updated.connected.single { it.entry.id == open.openConversations.first().id.entry }.live?.instance)
        assertEquals(6, open.allCount)
        assertEquals(4, open.conversationCount)
        assertTrue(open.history.isEmpty())

        val resolved = withThread(answered.copy(status = "resolved", changedAt = 150)).inbox
        assertEquals(5, resolved.allCount)
        assertEquals(3, resolved.conversationCount)
        assertEquals(answered.id, resolved.history.single().id)
        assertFalse(resolved.openConversations.any { it.id == answered.id })
    }

    @Test fun historyUsesResolutionAndDecisionTimesAcrossLocalMidnight() {
        val zone = ZoneId.of("America/Los_Angeles")
        val midnight = Instant.parse("2026-12-17T08:00:00Z").toEpochMilli()
        val goblin = Goblin(ItemId("a", "g"), "dev", "", null, null, null, null, false)
        val resolved = Conversation(ItemId("a", "c"), goblin.id, "resolved", emptyList(), "", changedAt = midnight + 1)
        fun decision(id: String, at: Long?, approved: Boolean) = HostRequest(ItemId("a", id), goblin.id,
            "decided", RequestKind.PACKAGE, approved = approved, decidedAt = at)
        val requests = listOf(decision("unknown", null, true), decision("before", midnight - 1, true),
            decision("at", midnight, false), decision("after", midnight + 2, true))
        val host = Connection.Live("instance", listOf(goblin), requests, listOf(resolved), MailboxFreshness.CURRENT)
        val inbox = Overview(listOf(ServerEntry("a", "desktop", "dev")), mapOf("a" to host)).inbox
        assertEquals(listOf("after", "c", "at", "before", "unknown"), inbox.history.map { it.id.remote })
        assertEquals(1, inbox.decidedToday(midnight - 1, zone))
        assertEquals(2, inbox.decidedToday(midnight + 3, zone))
        assertEquals(0, inbox.allCount)
        assertTrue(inbox.requests.isEmpty())
    }

    private var now = 2_000_000uL
    private val fake = FakeServer { now }.apply { seedOverview(true) }
    private val store = MemoryActions()
    private fun TestScope.start() = ConnectionManager(backgroundScope,
        ServerStore { listOf(ServerEntry("d", "desktop", "dev")) }, store) { fake.connect() }
        .also { testScheduler.runCurrent() }

    @Test fun directMessageLeavesTheInboxAnswerOpen() = runTest {
        val manager = start()
        val item = manager.overview().waiting.first()
        val thread = item.conversation!!
        val target = Destination("i1", item.goblin.id, thread)
        fake.directUnconfirmed = true
        assertEquals(Delivery.Unconfirmed, manager.write(target, "/review", direct = true))
        assertIs<Delivery.Sent>(manager.write(target, "/simplify", direct = true))
        testScheduler.runCurrent()
        assertEquals(1, manager.unconfirmed.value.size)
        val next = manager.overview().waiting.first { it.id == item.id }
        assertTrue(next.conversation!!.latest!!.direct)
        assertFalse(next.conversation!!.answered)
        assertIs<Outcome.Accepted>(manager.act("i1", next, "SQLite"))
        testScheduler.runCurrent()
        assertEquals("SQLite", manager.overview().done.single().answer)
        manager.close()
    }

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
