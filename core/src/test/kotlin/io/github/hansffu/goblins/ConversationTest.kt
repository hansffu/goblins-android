package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.test.*

class ConversationTest {
    private val fake = FakeServer { 2_000_000uL }.apply { seedOverview(true) }
    private val store = MemoryActions()
    private val goblin = ItemId("d", "s2")
    private val target = Destination("i1", goblin)
    private fun TestScope.start() = ConnectionManager(backgroundScope,
        ServerStore { listOf(ServerEntry("d", "desktop", "dev")) }, store) { fake.connect() }
        .also { testScheduler.runCurrent() }

    @Test fun staleQuestionAndLinkedAnswer() = runTest {
        val phone = start()
        val other = start()
        val thread = phone.overview().conversations.first()
        assertEquals("SQLite in-memory", thread.activeQuestion()?.recommendation)
        fake.askAgain()
        testScheduler.runCurrent()
        assertEquals(Delivery.NotSent, phone.write(target.copy(thread = thread), "SQLite in-memory", "m1"))
        val next = phone.overview().conversations.first()
        val question = assertNotNull(next.activeQuestion())
        assertIs<Delivery.Sent>(other.write(target.copy(thread = next), "Yes", question.id.remote))
        testScheduler.runCurrent()
        val answered = phone.overview().answered.single().conversation!!
        assertNull(answered.activeQuestion())
        assertEquals("Yes", answered.answerTo(question)?.body)
        assertFalse(answered.latest!!.read)
        assertEquals(1, fake.sends)
        assertEquals(Outcome.Rejected, phone.changeStatus(target.copy(thread = next)))
        phone.close()
        other.close()
    }

    @Test fun directMessageLeavesTheQuestionOpen() = runTest {
        val phone = start()
        val thread = phone.overview().conversations.first()
        val question = assertNotNull(thread.activeQuestion())
        assertIs<Delivery.Sent>(phone.write(target.copy(thread = thread), "/simplify", question.id.remote, direct = true))
        testScheduler.runCurrent()
        val next = phone.overview().conversations.first()
        assertTrue(next.latest!!.direct)
        assertEquals(question.id, next.activeQuestion()?.id)
        assertNull(next.answerTo(question))
        assertFalse(next.answered)
        assertTrue(phone.overview().done.none { it.answer == "/simplify" })
        phone.close()
    }

    @Test fun createResolveReopenStopAndKeepHistory() = runTest {
        val phone = start()
        val result = assertIs<Delivery.Sent>(phone.write(target, "First", subject = "Edited subject"))
        testScheduler.runCurrent()
        fun thread() = phone.overview().conversations.single { it.id.remote == result.conversation }
        assertEquals("Edited subject", thread().subject)
        assertEquals(goblin, thread().goblin)
        assertIs<Outcome.Accepted>(phone.changeStatus(target.copy(thread = thread())))
        testScheduler.runCurrent()
        assertEquals("resolved", thread().status)
        assertIs<Delivery.Sent>(phone.write(target.copy(thread = thread()), "Next"))
        testScheduler.runCurrent()
        assertEquals("open", thread().status)
        val old = target.copy(thread = thread())
        assertIs<Outcome.Accepted>(phone.stop(target))
        testScheduler.runCurrent()
        val host = phone.overview().hosts.single()
        assertEquals(goblin, host.live!!.inactive.single().id)
        assertTrue(host.waiting.none { it.goblin.id == goblin })
        assertEquals(2, Threads(host, host.live!!.inactive.single()).open.size)
        assertEquals(Delivery.NotSent, phone.write(old, "No"))
        phone.close()
    }

    @Test fun directMessageTakenRefusedAndUnconfirmed() = runTest {
        val phone = start()
        val taken = assertIs<Delivery.Sent>(phone.write(target, "/review", subject = "/review", direct = true, resolved = true))
        assertTrue(taken.message.direct)
        testScheduler.runCurrent()
        val thread = phone.overview().conversations.single { it.id.remote == taken.conversation }
        assertEquals("resolved", thread.status)
        assertTrue(thread.messages.single().direct)
        assertFalse(thread.messages.single().unread)

        fake.directRefusal = "the chat has an unfinished draft"
        assertEquals(Delivery.Refused("the chat has an unfinished draft"),
            phone.write(target.copy(thread = thread), "/review", direct = true))
        assertTrue(store.outstanding.value.isEmpty())

        fake.directUnconfirmed = true
        assertEquals(Delivery.Unconfirmed, phone.write(target.copy(thread = thread), "/simplify", direct = true))
        val pending = store.outstanding.value.values.single()
        assertTrue(pending.direct)
        // The same body can't go out again under a new key while it's unconfirmed.
        assertEquals(Delivery.Blocked, phone.write(target.copy(thread = thread), "/simplify", direct = true))
        val checked = assertIs<Delivery.Sent>(phone.checkDirect(pending))
        assertTrue(checked.message.direct)
        assertTrue(store.outstanding.value.isEmpty())
        assertEquals(4, fake.directSends)
        phone.close()
    }

    @Test fun dismissedDirectMessageIsNotChecked() = runTest {
        val phone = start()
        fake.directUnconfirmed = true
        assertEquals(Delivery.Unconfirmed, phone.write(target, "/review", subject = "/review", direct = true, resolved = true))
        val pending = store.outstanding.value.values.single()
        phone.dismissDirect(pending)
        testScheduler.runCurrent()
        assertTrue(store.outstanding.value.isEmpty())
        assertEquals(Delivery.NotSent, phone.checkDirect(pending))
        assertEquals(1, fake.directSends)
        phone.close()
    }

    @Test fun failedThenLostSendNeverReplays() = runTest {
        val phone = start()
        fake.sendError = -32004
        assertEquals(Delivery.NotSent, phone.write(target, "Try"))
        assertTrue(store.outstanding.value.isEmpty())
        fake.sendError = null
        fake.dropNextReply = true
        assertEquals(Delivery.Unconfirmed, phone.write(target, "Try"))
        phone.close()
        val recovered = start()
        assertEquals("Try", store.outstanding.value.values.single().body)
        assertEquals(Delivery.Blocked, recovered.write(target, "Try"))
        assertEquals(2, fake.sends)
        recovered.close()
    }

    @Test fun orderingUsesCurrentQueue() = runTest {
        val manager = start()
        val host = manager.overview().hosts.single()
        val g = host.goblins.getValue(goblin)
        val thread = host.conversations.first()
        val waiting = thread.copy(id = ItemId("d", "earlier"), changedAt = thread.changedAt - 100)
        val resolved = thread.copy(id = ItemId("d", "done"), status = "resolved")
        val answer = thread.messages.single().copy(id = ItemId("d", "reply"), fromHuman = true, question = false)
        val answered = thread.copy(id = ItemId("d", "answered"), messages = thread.messages + answer)
        val open = thread.copy(id = ItemId("d", "open"), status = "open",
            messages = listOf(answer.copy(createdAt = answer.createdAt + 50)))
        fun rows(vararg items: Conversation) =
            Threads(HostOverview(host.entry, host.live!!.copy(conversations = items.toList())), g)
        val rows = rows(open, answered, resolved, thread, waiting)
        assertEquals(listOf(waiting, thread, open, answered), rows.open)
        assertEquals(listOf(resolved), rows.resolved)
        assertTrue(rows.owes(thread))
        assertFalse(rows.owes(answered))
        manager.close()
    }

    @Test fun readAndIncomingReopenRequireServerEvidence() = runTest {
        val phone = start()
        fun first() = phone.overview().conversations.first()
        val result = assertIs<Delivery.Sent>(phone.write(target.copy(thread = first()), "Yes", "m1"))
        testScheduler.runCurrent()
        assertFalse(first().latest!!.read)
        fake.goblinRead(result.message.id.remote)
        testScheduler.runCurrent()
        assertTrue(first().latest!!.read)
        assertIs<Outcome.Accepted>(phone.changeStatus(target.copy(thread = first())))
        testScheduler.runCurrent()
        assertEquals("resolved", first().status)
        fake.askAgain()
        testScheduler.runCurrent()
        assertEquals("open", first().status)
        phone.close()
    }

    @Test fun transientPhasesRetainHistoryWithoutDispatch() = runTest {
        val phone = start()
        val original = phone.overview().conversations.first()
        fake.refuseStop = true
        assertEquals(Outcome.Rejected, phone.stop(target))
        fake.refuseStop = false
        fake.holdStopping = true
        assertIs<Outcome.Accepted>(phone.stop(target))
        for (phase in listOf(SessionPhase.STOPPING, SessionPhase.STARTING)) {
            if (phase == SessionPhase.STARTING) fake.starting("s2")
            testScheduler.runCurrent()
            val host = phone.overview().hosts.single()
            val g = host.live!!.inactive.single()
            assertEquals(phase, g.phase)
            assertEquals(original, Threads(host, g).open.single())
            assertTrue(host.waiting.none { it.goblin.id == goblin })
            assertEquals(Delivery.NotSent, phone.write(target.copy(thread = original), "No"))
        }
        assertEquals(0, fake.sends)
        phone.close()
    }

    @Test fun twoQuestionsCanHaveSameAnswerWhileOriginalStaysGuarded() = runTest {
        val phone = start()
        val item = phone.overview().waiting.first()
        val current = target.copy(thread = item.conversation)
        store.record(Send(ItemId("d", "uncertain"), goblin, "Yes", "c1", "m1", instance = "i1"))
        assertEquals(Delivery.Blocked, phone.write(current, "Different", "m1"))
        assertEquals(Delivery.Blocked, phone.write(current, "Yes"))
        assertEquals(0, fake.sends)
        fake.askAgain()
        testScheduler.runCurrent()
        val next = phone.overview().waiting.first().conversation!!
        fake.holdSendNotification = true
        val sent = assertIs<Delivery.Sent>(phone.write(target.copy(thread = next), "Yes", next.latest!!.id.remote))
        assertEquals(sent.message.id, phone.overview().answered.single().conversation!!.latest!!.id)
        assertEquals(Outcome.Rejected, phone.act("i1", item.copy(conversation = next), "Yes"))
        assertEquals(1, fake.sends)
        fake.releaseSendNotification()
        testScheduler.runCurrent()
        assertEquals(1, phone.overview().conversations.first().messages.count { it.id == sent.message.id })
        assertEquals("uncertain", store.outstanding.value.values.single().operation.remote)
        phone.close()
    }
}
