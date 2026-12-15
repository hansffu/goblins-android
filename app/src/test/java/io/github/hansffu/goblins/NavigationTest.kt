package io.github.hansffu.goblins

import io.github.hansffu.goblins.conversation.ThreadPage
import io.github.hansffu.goblins.conversation.afterRun
import io.github.hansffu.goblins.conversation.profile
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.home.attentionLabel
import io.github.hansffu.goblins.home.search
import io.github.hansffu.goblins.hosts.Hosts
import io.github.hansffu.goblins.hosts.trust
import io.github.hansffu.goblins.inbox.Review
import io.github.hansffu.goblins.navigation.Root
import io.github.hansffu.goblins.navigation.TabState
import io.github.hansffu.goblins.ui.components.context
import io.github.hansffu.goblins.ui.components.plain
import io.github.hansffu.goblins.ui.components.safeLine
import kotlin.test.*

class NavigationTest {
    private val entry = ServerEntry("desk", "Desktop", "dev")
    private fun id(remote: String) = ItemId(entry.id, remote)
    private val g = Goblin(id("s1"), "lead", "review-bot", Activity.UNKNOWN, id("/work/goblins"),
        Raid(id("r1"), "release", false), null, false, "feat/pg-pool")
    private val question = Message(id("m1"), "private body", false)
    private val thread = Conversation(id("c"), g.id, "blocking", listOf(question), "Pool swap")
    private val request = HostRequest(id("p"), g.id, "pending", RequestKind.PORT)
    private val live = Connection.Live("i1", listOf(g), listOf(request), listOf(thread), MailboxFreshness.CURRENT)
    private fun overview(connection: Connection) = Overview(listOf(entry), mapOf(entry.id to connection))

    @Test fun onePerConversationAndAnswerEvidence() {
        val reply = question.copy(id = id("m2"), fromHuman = true)
        fun count(vararg messages: Message) = overview(live.copy(conversations = listOf(
            thread.copy(messages = messages.toList()), thread.copy(id = id("other"), status = "open")
        ))).waiting.size
        assertEquals(2, count(question, question.copy(id = id("m3"))))
        assertEquals(1, count(question, reply))
        assertEquals(2, count(question, reply, question.copy(id = id("m4"))))
        assertEquals(0, overview(live.copy(goblins = emptyList())).waiting.size)
        assertEquals(0, overview(live.copy(requests = listOf(request.copy(state = "decided")),
            conversations = listOf(thread.copy(status = "resolved")))).waiting.size)
        assertEquals(0, overview(Connection.Offline).waiting.size)
        assertEquals(Activity.UNKNOWN, overview(live).goblins.single().activity)
    }

    @Test fun slowConnectionAndSearchScope() {
        assertEquals(0, overview(Connection.Connecting()).attention)
        assertEquals(1, overview(Connection.Connecting(true)).attention)
        assertEquals(1, overview(Connection.Incompatible(Incompatibility.SUBSCRIPTION)).attention)
        assertEquals("1 offline", overview(Connection.Offline).attentionLabel())
        assertEquals("1 needs attention", overview(Connection.Connecting(true)).attentionLabel())
        assertNull(overview(live).attentionLabel())
        assertTrue(overview(live).search("/work").projects.isEmpty())
        assertEquals(listOf(g.project), overview(live).search("GOBLINS").projects)
        assertTrue(overview(live).search(" ").goblins.isEmpty())
        assertEquals(listOf(g), overview(live).search("LEAD").goblins)
        assertEquals(listOf(thread), overview(live).search("swap").threads)
        assertTrue(overview(live).search("private").threads.isEmpty())
        assertTrue(overview(Connection.Offline).search("lead").goblins.isEmpty())
        assertNull(overview(live).host("desk", "previous"))
    }

    @Test fun notificationTargetsSelectTheirTabWithoutChangingTheSavedTab() {
        val tabs = TabState(inbox = false, openRoot = false)
        assertFalse(tabs.selected(null))
        assertTrue(tabs.selected(Review("desk", "i1", "s1", "p")))
        assertTrue(tabs.selected(Root))
        assertFalse(tabs.inbox)
        tabs.inbox = true
        assertFalse(tabs.selected(Hosts))
        assertFalse(tabs.selected(ThreadPage("desk", "i1", "s1", "c")))
        assertTrue(tabs.selected(null))
    }

    @Test fun contextAndRunTargets() {
        assertEquals("Desktop › goblins › feat/pg-pool · release", g.context("Desktop"))
        assertEquals("Desktop", g.copy(project = null, raid = null, branch = null).context("Desktop"))
        assertEquals("abc   def", plain("abc\n\u202e\tdef"))
        assertEquals("  ab cd  ", safeLine("  ab\u202ecd  "))
        val profile = overview(live).profile(g.id)
        assertEquals(profile, profile.afterRun(null))
        assertEquals(ThreadPage("desk", "i1", "s1", "c"), profile.afterRun("c"))
    }

    @Test fun bothMethodsDescribeFullAuthorityAndUnrestrictedSsh() {
        for (key in listOf(null, "goblins-phone-test")) {
            val copy = entry.copy(keyAlias = key).trust()
            assertContains(copy, "any command as dev on Desktop")
            assertContains(copy, "full Goblins access")
            assertContains(copy, "approve Host commands outside the Sandbox")
            assertFalse(copy.contains("restricted key"))
        }
    }
}
