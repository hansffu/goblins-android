package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.async

class RaidTest {
    private val fake = FakeServer { 2_000_000uL }.apply { seedOverview(true) }
    private val other = FakeServer().apply { seedOverview(true) }
    private val pending = MemoryActions()
    private fun id(remote: String) = ItemId("a", remote)
    private val raid = id("r1")
    private fun TestScope.start() = ConnectionManager(backgroundScope,
        ServerStore { listOf("a", "b").map { ServerEntry(it, it, "dev") } }, pending) {
        if (it.id == "a") fake.connect() else other.connect()
    }.also { testScheduler.runCurrent() }
    private fun ConnectionManager.live() = connections.value["a"] as Connection.Live
    private fun ConnectionManager.current() = live().roster(raid)!!

    @Test fun ownershipPreservesOriginAndLiveHome() = runTest {
        val phone = start()
        val before = phone.current()
        assertEquals(id("s1"), before.member(id("s3"))?.creator)
        assertEquals("docs-writer is now Raid owner.", phone.changeRaid(before, RaidAction.Owner(id("s4"))))
        testScheduler.runCurrent()
        val after = phone.current()
        assertEquals(id("s4"), after.owner)
        assertEquals(before.members, after.members)
        assertTrue(phone.live().goblins.single { it.id == id("s4") }.owner)
        assertFalse(phone.live().goblins.single { it.id == id("s1") }.owner)
        phone.changeRaid(before, RaidAction.Dissolve(true))
        phone.changeRaid(after, RaidAction.Remove(ItemId("b", "s4")))
        assertEquals(1, fake.raidWrites)
        assertEquals(0, other.raidWrites)
        phone.close()
    }

    @Test fun roleInviteAndStaleSelection() = runTest {
        fake.raidCandidates()
        val phone = start()
        val old = phone.current()
        val free = phone.live().goblins.filter { it.raid == null }
        val busy = phone.live().goblins.single { it.id == id("s7") }
        phone.changeRaid(old, RaidAction.Add(mapOf(busy to null)))
        phone.changeRaid(old, RaidAction.Role(id("s3"), ""))
        phone.changeRaid(old, RaidAction.Role(id("s3"), "West team"))
        assertEquals(0, fake.raidWrites)
        val result = phone.changeRaid(old, RaidAction.Add(free.associateWith { "qa-2" }))
        testScheduler.runCurrent()
        assertTrue(result.contains("Added shell"), result)
        free.forEach { assertEquals("qa-2", phone.current().member(it.id)?.role, result) }
        assertEquals(3, fake.raidWrites)
        phone.changeRaid(old, RaidAction.Add(free.associateWith { null }))
        assertEquals(3, fake.raidWrites)
        phone.close()
    }

    @Test fun pauseResumeStopAndDissolve() = runTest {
        val phone = start()
        assertContains(phone.changeRaid(phone.current(), RaidAction.Remove(id("s1"))), "Raid paused")
        testScheduler.runCurrent()
        assertTrue(phone.overview().home.raids.single { it.raid.id == raid }.raid.paused)
        assertNull(phone.live().goblins.first().raid)
        phone.changeRaid(phone.current(), RaidAction.Stop(setOf(id("s2"), id("s3"))))
        testScheduler.runCurrent()
        assertEquals(1, phone.current().members.size)
        phone.changeRaid(phone.current(), RaidAction.Owner(id("s4")))
        testScheduler.runCurrent()
        assertFalse(phone.current().raid.paused)
        assertContains(phone.changeRaid(phone.current(), RaidAction.Dissolve(false)), "keep running")
        testScheduler.runCurrent()
        assertNull(phone.live().roster(raid))
        assertEquals(3, phone.live().goblins.size)
        phone.close()
    }

    @Test fun historyIncludesDepartedAndOnlyThisEntry() = runTest {
        val phone = start()
        val history = assertNotNull(phone.live().history)
        assertEquals(listOf("a1", "a2", "a3"), history.messages.map { it.id })
        assertTrue(history.messages.all { it.raid == raid })
        assertEquals(2, history.messages.count { it.involves(id("s2")) })
        phone.changeRaid(phone.current(), RaidAction.Remove(id("s2")))
        testScheduler.runCurrent()
        assertNull(phone.current().member(id("s2")))
        assertEquals(history, phone.live().history)
        phone.close()
    }

    @Test fun retainedEvidenceExcludesHostAndReusedNames() = runTest {
        val phone = start()
        fake.historyEdges()
        fake.changeDesktopForRaid()
        testScheduler.runCurrent()
        val history = assertNotNull(phone.live().history)
        assertTrue(history.missingReplies)
        assertEquals(listOf("a1", "a2", "a3", "chain"), history.messages.filter { it.raid == raid }.map { it.id })
        assertFalse(history.messages.any { it.involves(id("s9")) })
        assertEquals("test-runner", phone.current().member(id("s9"))?.name)
        assertEquals(setOf(raid to id("s4")), history.invited)
        fake.trimHistory(2)
        testScheduler.runCurrent()
        assertTrue(phone.live().history!!.incomplete)
        assertTrue(phone.live().history!!.invited.isEmpty())
        phone.close()
    }

    @Test fun inviteAfterLeavingAndLastRemoval() = runTest {
        val phone = start()
        phone.changeRaid(phone.current(), RaidAction.Remove(id("s4")))
        testScheduler.runCurrent()
        assertTrue(phone.live().history!!.invited.isEmpty())
        val writer = phone.live().goblins.single { it.id == id("s4") }
        phone.changeRaid(phone.current(), RaidAction.Add(mapOf(writer to null)))
        testScheduler.runCurrent()
        assertEquals(setOf(raid to writer.id), phone.live().history!!.invited)
        for (member in listOf("s2", "s3", "s4")) {
            phone.changeRaid(phone.current(), RaidAction.Remove(id(member)))
            testScheduler.runCurrent()
        }
        assertContains(phone.changeRaid(phone.current(), RaidAction.Remove(id("s1"))), "Raid dissolved")
        testScheduler.runCurrent()
        assertNull(phone.live().roster(raid))
        assertEquals(5, phone.live().goblins.size)
        phone.close()
    }

    @Test fun changedDuringPreflightBlocksWrite() = runTest {
        val phone = start()
        val original = phone.current()
        fake.delayNext = "raids.members"
        val outcome = async { phone.changeRaid(original, RaidAction.Remove(id("s3"))) }
        testScheduler.runCurrent()
        fake.changeDesktopForRaid()
        testScheduler.runCurrent()
        fake.releaseReply()
        assertContains(outcome.await(), "Nothing was sent")
        assertEquals(0, fake.raidWrites)
        assertTrue(pending.outstanding.value.isEmpty())
        fake.restart()
        phone.reconnect("a")
        testScheduler.runCurrent()
        assertContains(phone.changeRaid(original, RaidAction.Dissolve(true)), "Nothing was sent")
        assertEquals(0, fake.raidWrites)
        phone.close()
    }

    @Test fun trafficDuringHistoryReadKeepsContentAndResumesAtCursor() = runTest {
        val phone = start()
        val before = assertNotNull(phone.live().history)
        fake.delayNext = "communications.list"
        fake.historyEdges()
        testScheduler.runCurrent()
        assertNull(fake.delayNext)
        repeat(5) {
            fake.historyTraffic(1)
            testScheduler.runCurrent()
            assertEquals(before, phone.live().history)
        }
        fake.releaseReply()
        testScheduler.runCurrent()
        assertTrue(phone.live().history!!.messages.any { it.id == "chain" })
        assertEquals(listOf(0uL, 2uL, 4uL, 5uL, 7uL, 9uL, 11uL, 13uL), fake.historyCursors)
        phone.close()
    }

    @Test fun malformedHistoryDoesNotDisconnectOrClearHome() = runTest {
        val phone = start()
        val before = assertNotNull(phone.live().history)
        fake.invalidHistory = true
        fake.historyTraffic(1)
        testScheduler.runCurrent()
        val partial = assertNotNull(phone.live().history)
        assertTrue(partial.incomplete)
        assertEquals(before.messages, partial.messages)
        assertTrue(phone.overview().home.raids.any { it.raid.id == raid })
        assertEquals(MailboxFreshness.CURRENT, phone.live().mailbox)
        fake.invalidHistory = false
        fake.historyTraffic(1)
        testScheduler.runCurrent()
        assertEquals(before, phone.live().history)
        assertEquals(1, fake.connections)
        phone.close()
    }

    @Test fun activityIsIncidentalAndOnlyOwnerTransitionsChangeGeneration() = runTest {
        val phone = start()
        val initial = phone.current()
        val candidate = phone.live().goblins.single { it.raid == null }
        val add = RaidAction.Add(mapOf(candidate to "qa"))
        fake.refreshActivity(candidate.id.remote)
        testScheduler.runCurrent()
        val now = phone.live().goblins.single { it.id == candidate.id }
        assertNotEquals(now.activity, candidate.activity)
        assertTrue(candidate.canStillInvite(now))
        assertFalse(candidate.canStillInvite(now.copy(configuration = "changed")))
        assertTrue(phone.live().allows(initial, add))
        assertContains(phone.changeRaid(initial, add), "Added shell")
        testScheduler.runCurrent()
        assertEquals(initial.generation, phone.current().generation)
        phone.changeRaid(phone.current(), RaidAction.Remove(candidate.id))
        testScheduler.runCurrent()
        assertEquals(initial.generation, phone.current().generation)
        phone.changeRaid(phone.current(), RaidAction.Remove(id("s1")))
        testScheduler.runCurrent()
        assertEquals(initial.generation + 1uL, phone.current().generation)
        phone.changeRaid(phone.current(), RaidAction.Owner(id("s2")))
        testScheduler.runCurrent()
        assertEquals(initial.generation + 2uL, phone.current().generation)
        phone.close()
    }

    @Test fun lostReplyIsDurableAndNeverReplayed() = runTest {
        val phone = start()
        fake.dropNextReply = true
        assertContains(phone.changeRaid(phone.current(), RaidAction.Dissolve(true)), "Unconfirmed")
        phone.close()
        val restored = start()
        assertTrue(restored.unconfirmed.value.values.single().raidOperation)
        assertEquals(1, fake.raidWrites)
        assertEquals(listOf("shell"), restored.live().goblins.map { it.agentName })
        restored.close()
    }
}
