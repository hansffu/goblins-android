package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.test.*

class StartWorkTest {
    private val fake = FakeServer().apply { seedOverview(true) }
    private val store = MemoryActions()
    private fun TestScope.phone() = ConnectionManager(backgroundScope,
        ServerStore { listOf(ServerEntry("a", "desk", "dev")) }, store) { fake.connect() }
        .also { testScheduler.runCurrent() }
    private fun ConnectionManager.work(): RunWork {
        val row = overview().goblins.first()
        return RunWork(row.project!!, "i1", row.launch!!, "Review this", row.raid)
    }

    @Test fun observedLaunchJoinsExactRaidAndMessagesOnlyNewGoblin() = runTest {
        val phone = phone()
        val work = phone.work()
        assertEquals(3, phone.recentProjects("a", "i1").distinctBy { it.project }.size)
        val result = assertIs<RunResult.Done>(phone.startWork(work))
        testScheduler.runCurrent()
        val row = phone.overview().goblins.single { it.id.remote == result.session }
        assertEquals(work.config, row.launch)
        assertEquals(work.project, row.project)
        assertEquals(work.raid?.id, row.raid?.id)
        assertEquals(row.id, phone.overview().conversations.single { it.id.remote == result.conversation }.goblin)
        assertTrue(store.outstanding.value.isEmpty())
        phone.close()
    }

    @Test fun staleOrRefusedDoesNotLaunchAndBlankMessageSkipsDelivery() = runTest {
        val phone = phone()
        val work = phone.work()
        assertIs<RunResult.Refused>(phone.startWork(work.copy(instance = "old")))
        assertIs<RunResult.Refused>(phone.startWork(work.copy(raid = work.raid!!.copy(id = ItemId("b","r1")))))
        assertIs<RunResult.Refused>(phone.startWork(work.copy(config = work.config.copy(manifest = "/missing"))))
        assertEquals(0, fake.starts)
        assertEquals(RunResult.Done("run1", null), phone.startWork(work.copy(message = "", raid = null)))
        assertEquals(0, fake.sends)
        phone.close()
    }

    @Test fun lostLaunchReplySurvivesRecreation() = runTest {
        val phone = phone()
        val work = phone.work()
        fake.dropStartReply = true
        assertTrue(assertIs<RunResult.Incomplete>(phone.startWork(work)).uncertain)
        phone.close()
        val next = phone()
        assertTrue(assertIs<RunResult.Incomplete>(next.startWork(work)).uncertain)
        assertEquals(1, fake.starts)
        assertEquals(0, fake.sends)
        next.close()
    }

    @Test fun immediateExitIsConfirmedWithoutSendingOrLockingProject() = runTest {
        val phone = phone()
        val work = phone.work().copy(raid = null)
        fake.stopOnStart = true
        val stopped = assertIs<RunResult.Incomplete>(phone.startWork(work))
        assertFalse(stopped.uncertain)
        assertFalse(stopped.canRetryMessage)
        assertContains(stopped.reason, "started, then stopped")
        assertEquals("run1", stopped.session)
        assertTrue(store.outstanding.value.isEmpty())
        assertEquals(0, fake.sends)
        fake.stopOnStart = false
        assertIs<RunResult.Done>(phone.startWork(work))
        phone.close()
    }

    @Test fun messageFailureNeverRepeatsLaunch() = runTest {
        val phone = phone()
        val work = phone.work()
        fake.sendError = -32602
        assertTrue(assertIs<RunResult.Incomplete>(phone.startWork(work)).canRetryMessage)
        fake.sendError = null
        fake.dropNextReply = true
        val lost = work.copy(message = "Another task")
        val uncertain = assertIs<RunResult.Incomplete>(phone.startWork(lost))
        assertTrue(uncertain.uncertain)
        assertFalse(uncertain.canRetryMessage)
        phone.close()
        val next = phone()
        val pending = store.outstanding.value.values.single()
        assertTrue(pending.blocks(ItemId("a", "run2"), null, null, lost.message))
        assertEquals(Delivery.Blocked, next.write(Destination("i1", pending.goblin), lost.message))
        assertEquals(2, fake.starts)
        assertEquals(2, fake.sends)
        next.close()
    }
}
