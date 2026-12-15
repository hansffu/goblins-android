package io.github.hansffu.goblins.domain

import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class HomeTest {
    private val entries = listOf("a", "b").map { ServerEntry(it, "host-$it", "dev") }

    @Test fun twoIndependentSubscriptionsAndAnotherClient() = runTest {
        val servers = entries.associate { it.id to FakeServer().apply { seedOverview(true) } }
        ConnectionManager(backgroundScope, ServerStore { entries }, MemoryActions()) {
            servers.getValue(it.id).connect()
        }.use { manager ->
            fun current(): Home {
                testScheduler.runCurrent()
                return manager.overview().home
            }
            val start = current()
            assertEquals(listOf("a", "b"), start.raids.map { it.host.id })
            assertEquals(listOf("a", "b"), start.independent.map { it.host.id })
            val raid = start.raids.first()
            assertEquals(4, raid.members)
            assertEquals(listOf("/work/goblins", "/work/goblins-docs"), raid.projects.map { it.path?.remote })
            val group = raid.projects.first().rows
            assertEquals(listOf("lead", "api-refactor", "test-runner"), group.map { it.goblin.agentName })
            assertTrue(group[0].unread)
            assertTrue(group[1].question && !group[1].unread)
            assertTrue(group[2].request && group[2].unread)
            assertEquals(Activity.WORKING, group[2].goblin.activity)
            val shell = start.independent.first().rows.single().goblin
            assertNull(shell.activity)
            assertEquals("bash", shell.configuration)
            servers.getValue("a").changeDesktop()
            val changed = current()
            assertEquals(start.raids.last(), changed.raids.last())
            val members = changed.raids.first().projects.single().rows
            assertEquals(listOf("lead", "api-refactor", "newcomer"), members.map { it.goblin.agentName })
            assertEquals(Activity.IDLE, members.first().goblin.activity)
            assertEquals("test-runner", changed.independent.first().rows.single().goblin.agentName)
            servers.getValue("a").disconnect()
            assertEquals(listOf(start.raids.last()), current().raids)
            assertEquals(listOf(start.independent.last()), current().independent)
        }
    }

    @Test fun numericAllocationOrderAndFullPathIdentity() {
        fun id(value: String) = ItemId("a", value)
        fun member(n: Int, raid: Int, path: String) = Goblin(id("i-s$n"), "g$n", "test", null,
            id(path), Raid(id("i-raid$raid"), "r$raid", false), null, false)
        val rows = listOf(member(10, 2, "/a/app"), member(11, 12, "/a/app"),
            member(9, 2, "/b/app"), member(3, 2, "/a/app"))
        fun home(list: List<Goblin>) = Overview(entries.take(1), mapOf("a" to
            Connection.Live("i", list, emptyList(), emptyList(), MailboxFreshness.CURRENT))).home
        val raids = home(rows).raids
        assertEquals(raids, home(rows.reversed()).raids)
        assertEquals(listOf("r2", "r12"), raids.map { it.raid.name })
        assertEquals(listOf("/a/app", "/b/app"), raids.first().projects.map { it.path?.remote })
        assertEquals(listOf("g3", "g10"), raids.first().projects.first().rows.map { it.goblin.agentName })
    }
}
