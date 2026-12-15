package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.launch

class RequestTest {
    private val server = FakeServer().apply { seedRequests() }
    private val store = MemoryActions()
    private fun TestScope.start(source: FakeServer = server) = ConnectionManager(backgroundScope,
        ServerStore { listOf(ServerEntry("d", "desktop", "dev")) }, store) { source.connect() }
        .also { testScheduler.runCurrent() }

    @Test fun reviewAndProgress() = runTest {
        val manager = start()
        val items = manager.overview().waiting.filter { it.request != null }
        assertEquals(5, items.size)
        assertEquals(setOf("port", "package"), items.filter { it.request!!.quick }.map { it.id.remote }.toSet())
        for (item in items) {
            if (!item.request!!.quick) assertEquals(Outcome.Rejected, manager.act("i1", item, approve = true))
            assertIs<Outcome.Accepted>(manager.act("i1", item, approve = true, reviewed = true))
            assertEquals(Outcome.Rejected, manager.act("i1", item, approve = false, reviewed = true))
        }
        server.changeRequest("p2", "finished", true, exit = 2)
        testScheduler.runCurrent()
        val done = manager.overview().done
        assertEquals(5, done.size)
        val cmd = done.single { it.item.id.remote == "p2" }.item.request!!
        assertEquals(2, manager.commandResult("i1", cmd)?.exit)
        assertNull(manager.commandResult("old", cmd))
        assertEquals(5, server.decisions)
        manager.close()
    }

    @Test fun staleAndUncertain() = runTest {
        val manager = start()
        val old = manager.overview().waiting.single { it.id.remote == "p2" }
        server.changeRequest("p2", replace = true)
        testScheduler.runCurrent()
        assertEquals(Outcome.Rejected, manager.act("i1", old, approve = true, reviewed = true))
        assertEquals(0, server.decisions)
        val current = manager.overview().waiting.single { it.id == old.id }
        server.decisionError = -32603
        assertEquals(Outcome.Unconfirmed, manager.act("i1", current, approve = false, reviewed = true))
        manager.close()
        val restored = start()
        assertEquals(Outcome.Rejected, restored.act("i1", current, approve = true, reviewed = true))
        assertEquals(1, server.decisions)
        assertTrue(restored.overview().done.isEmpty())
        server.changeRequest("p2", "withdrawn")
        testScheduler.runCurrent()
        assertTrue(store.outstanding.value.isEmpty())
        assertTrue(restored.overview().done.isEmpty())
        restored.close()
    }

    @Test fun uncertainSurvivesAbsenceAndSettlesOnlyOnMatchingEvidence() = runTest {
        val manager = start()
        val port = manager.overview().waiting.single { it.id.remote == "port" }
        server.decisionError = -32010
        assertEquals(Outcome.Unconfirmed, manager.act("i1", port, approve = true))
        server.changeRequest("package", "ready", true)
        testScheduler.runCurrent()
        assertTrue(port.matches(store.outstanding.value.values.single()))
        server.changeRequest("port", remove = true)
        testScheduler.runCurrent()
        assertTrue(port.matches(store.outstanding.value.values.single()))
        manager.close()
        val resumed = FakeServer().apply { seedRequests() }
        val restored = start(resumed)
        assertTrue(port.matches(store.outstanding.value.values.single()))
        resumed.changeRequest("port", "denied", false)
        testScheduler.runCurrent()
        assertTrue(store.outstanding.value.isEmpty())
        assertEquals("Denied", restored.overview().done.single().answer)
        assertEquals(1, server.decisions)
        restored.close()
    }

    @Test fun malformedOrEditedPreviewCannotBeDecidedEvenInReview() = runTest {
        val manager = start()
        val command = manager.overview().waiting.single { it.id.remote == "p2" }
        val edited = command.copy(request = command.request!!.copy(reason = "changed"))
        assertEquals(Outcome.Rejected, manager.act("i1", edited, approve = true, reviewed = true))
        server.malformedPreviews()
        testScheduler.runCurrent()
        for (item in manager.overview().waiting.filter { it.request != null }) {
            assertEquals(Outcome.Rejected, manager.act("i1", item, approve = false, reviewed = true))
        }
        assertEquals(0, server.decisions)
        manager.close()
    }

    @Test fun closingReviewDoesNotInterruptStatusOrTheNextDecision() = runTest {
        val manager = start()
        server.changeRequest("p2", "finished", true, exit = 0)
        testScheduler.runCurrent()
        val request = manager.overview().done.single().item.request!!
        server.delayNext = "host.status"
        val screen = launch { manager.commandResult("i1", request) }
        testScheduler.runCurrent()
        screen.cancel()
        testScheduler.runCurrent()
        server.releaseReply()
        testScheduler.runCurrent()
        val port = manager.overview().waiting.single { it.id.remote == "port" }
        assertIs<Outcome.Accepted>(manager.act("i1", port, approve = true))
        assertEquals(1, server.connections)
        manager.close()
    }

    @Test fun onlyRelevantContextInvalidatesTheSeenRequest() = runTest {
        val manager = start()
        val original = manager.overview().waiting.single { it.id.remote == "p2" }
        val g = original.goblin
        val request = original.request!!
        assertEquals(request.context(g), request.context(g.copy(raid = g.raid!!.copy(memberCount = 20))))
        server.refreshActivity("s2")
        testScheduler.runCurrent()
        assertNotEquals(g.activity, manager.overview().waiting.single { it.id == original.id }.goblin.activity)
        for (changed in listOf(g.copy(project = ItemId("d", "/other")), g.copy(phase = SessionPhase.STOPPED),
                g.copy(raid = null), g.copy(branch = "other"))) {
            assertEquals(Outcome.Rejected, manager.act("i1", original.copy(goblin = changed), approve = true, reviewed = true))
        }
        assertEquals(0, server.decisions)
        assertIs<Outcome.Accepted>(manager.act("i1", original, approve = true, reviewed = true))
        assertEquals(1, server.decisions)
        manager.close()
    }
}
