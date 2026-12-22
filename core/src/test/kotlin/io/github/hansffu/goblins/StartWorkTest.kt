package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.Field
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

    @Test fun discoveryWithoutSessionsLaunchesCanonicalTargetWithoutOverrides() = runTest {
        fake.seedEmpty()
        val phone = phone()
        assertTrue(phone.overview().goblins.isEmpty())
        val list = assertIs<Configurations.Available>(phone.configurations("a", "i1"))
        assertEquals(listOf("bash", "codex", "reviewer"), list.choices.map { it.name })
        val work = RunWork(ItemId("a", "/work/new"), "i1", list.choices.last(), "")
        assertIs<RunResult.Done>(phone.startWork(work))
        val launch = assertNotNull(fake.lastLaunch)
        assertEquals("/manifest/current.json", launch.configuration)
        assertEquals(Field.Present("reviewer"), launch.name)
        assertEquals(Field.Missing, launch.options)
        assertEquals(Field.Missing, launch.scope)
        phone.close()
    }

    @Test fun discoveryErrorsDifferFromEmptyAndOlderServersSkipTheCall() = runTest {
        fake.supportsConfigurations = false
        val phone = phone()
        assertEquals(Configurations.Unsupported, phone.configurations("a", "i1"))
        assertEquals(0, fake.discoveries)
        val first = phone.overview().connected.single().live!!.connectionId
        fake.supportsConfigurations = true
        phone.reconnect("a")
        testScheduler.runCurrent()
        assertNotEquals(first, phone.overview().connected.single().live!!.connectionId)
        fake.configurationError = -32601
        assertEquals(Configurations.Unsupported, phone.configurations("a", "i1"))
        fake.configurationError = -32009
        assertEquals(Configurations.Unavailable, phone.configurations("a", "i1"))
        fake.configurationError = null
        fake.configurations = fake.configurations.copy(targets = emptyList())
        assertTrue(assertIs<Configurations.Available>(phone.configurations("a", "i1")).choices.isEmpty())
        assertEquals(Configurations.Unavailable, phone.configurations("a", "old"))
        assertEquals(3, fake.discoveries)
        phone.close()
    }

    @Test fun discoveredOverridesRequireUnchangedManifestAndTargetBeforeJoiningRaid() = runTest {
        val phone = phone()
        val list = assertIs<Configurations.Available>(phone.configurations("a", "i1"))
        val codex = list.choices.single { it.name == "codex" }
        val work = phone.work().copy(config = codex.copy(options = mapOf("effort" to "high")))
        val original = fake.configurations
        fake.configurations = original.copy(configuration = "/new")
        assertIs<RunResult.Refused>(phone.startWork(work))
        fake.configurations = original.copy(targets = original.targets.map { it.copy(options = emptyMap()) })
        assertIs<RunResult.Refused>(phone.startWork(work))
        fake.configurations = original
        assertIs<RunResult.Refused>(phone.startWork(work.copy(config = codex.copy(options = mapOf("effort" to "unknown")))))
        assertEquals(0, fake.starts)
        assertIs<RunResult.Done>(phone.startWork(work))
        assertEquals(Field.Present(work.config.options), fake.lastLaunch?.options)
        assertEquals(Field.Present(work.raid!!.name), fake.lastLaunch?.raid)
        phone.close()
    }

    @Test fun selectedDirectoryAndGrantsDoNotChangeNewLaunches() = runTest {
        val phone = phone()
        val member = phone.overview().goblins.single { it.id.remote == "s2" }
        val project = ItemId("a", "/work/goblins")
        assertEquals(project, member.project)
        val recent = phone.recentProjects("a", "i1")
        assertEquals(3, recent.count { it.project == project })
        val work = RunWork(member.project!!, "i1", member.launch!!, "", member.raid)
        assertIs<RunResult.Done>(phone.startWork(work))
        val launch = assertNotNull(fake.lastLaunch)
        assertEquals(Field.Present(project.remote), launch.cwd)
        assertEquals(Field.Missing, launch.grants)
        phone.close()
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

    @Test fun newRaidOwnerGetsRoleBeforeMessaging() = runTest {
        val phone = phone()
        val work = phone.work().copy(raid = null, newRaid = "new-team", role = "lead")
        val done = assertIs<RunResult.Done>(phone.startWork(work))
        testScheduler.runCurrent()
        val roster = phone.overview().connected.single().live!!.rosters.single { it.raid.name == work.newRaid }
        assertEquals(done.session, roster.owner?.remote)
        assertEquals("lead", roster.members.single().role)
        assertEquals(1, fake.sends)
        assertEquals(1, fake.starts)
        assertTrue(store.outstanding.value.isEmpty())
        phone.close()
    }

    @Test fun invalidChoicesAndKnownCollisionsNeverStart() = runTest {
        val phone = phone()
        val work = phone.work()
        for (bad in listOf(work.copy(raid = null, newRaid = work.raid!!.name),
            work.copy(raid = null, newRaid = "Not valid"), work.copy(role = "Bad"),
            work.copy(raid = null, role = "qa"), work.copy(newRaid = "another"))) {
            assertIs<RunResult.Refused>(phone.startWork(bad))
        }
        assertEquals(0, fake.starts)
        phone.close()
    }

    @Test fun concurrentCreatorAndMissingMembershipPreventRoleAndMessage() = runTest {
        val phone = phone()
        val work = phone.work().copy(role = "qa")
        fake.concurrentRaidOwner = "s4"
        val collision = assertIs<RunResult.Incomplete>(phone.startWork(work.copy(raid = null, newRaid = "race")))
        assertTrue(collision.uncertain)
        assertContains(collision.reason, "running in race")
        fake.omitLaunchRaid = true
        val missing = assertIs<RunResult.Incomplete>(phone.startWork(work))
        assertContains(missing.reason, "isn’t in")
        assertEquals(0, fake.raidWrites)
        assertEquals(0, fake.sends)
        assertEquals(2, fake.starts)
        phone.close()
    }

    @Test fun roleRefusalAndLostReplyKeepMessageUnsent() = runTest {
        val phone = phone()
        val work = phone.work().copy(role = "qa")
        fake.refuseRole = true
        val refused = assertIs<RunResult.Incomplete>(phone.startWork(work))
        assertFalse(refused.uncertain)
        assertContains(refused.reason, "First message was not sent")
        fake.refuseRole = false
        fake.dropNextReply = true
        val lost = assertIs<RunResult.Incomplete>(phone.startWork(work))
        assertTrue(lost.uncertain)
        assertFalse(lost.canRetryMessage)
        assertEquals(2, fake.starts)
        assertEquals(0, fake.sends)
        phone.close()
    }
}
