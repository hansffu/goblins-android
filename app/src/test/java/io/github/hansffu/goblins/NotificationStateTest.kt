package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.notifications.*
import kotlin.test.*

class NotificationStateTest {
    private fun id(value: String) = ItemId("box", value)
    private val goblin = Goblin(id("g"), "builder", "codex", null, id("/a/web"), null, null, false)
    private val message = Message(id("m"), "Proceed?", false, question = true, options = listOf("Yes", "No"))
    private val thread = Conversation(id("t"), goblin.id, "blocking", listOf(message), "work")
    private val item = WaitingItem(goblin, thread)
    private val request = HostRequest(id("t"), goblin.id, "pending", RequestKind.PACKAGE, "jq", approval = "a")
    private fun shade(item: WaitingItem) = ShadeItem(item, "box", "i1", "token")

    @Test fun mutedCatchUpKeepsASilentGroupOnlyForVisibleChildren() {
        assertNull(serverGroup(emptyList(), false))
        assertNull(serverGroup(emptyList(), true))
        val visible = listOf(Category.COMMANDS, Category.REQUESTS, Category.QUESTIONS)
        assertEquals(ServerGroup(Category.SUMMARY, 1), serverGroup(visible.take(1), true))
        for (size in 1..visible.size) {
            val group = assertNotNull(serverGroup(visible.take(size), false))
            assertEquals(ServerGroup(visible[size - 1], size), group)
            assertFalse(group.alerts(true))
            assertFalse(group.alerts(false))
        }
        val enabled = assertNotNull(serverGroup(visible, true))
        assertEquals(Category.SUMMARY, enabled.channel)
        assertFalse(enabled.alerts(false))
        assertTrue(enabled.alerts(true))
    }

    @Test fun sameWaitSurvivesRemovalRestartAndAdditionalGoblinMessages() {
        val before = item.record(null).copy(alerted = true, dismissed = true, removed = true)
        val next = message.copy(id = id("m2"))
        assertEquals(before, item.copy(conversation = thread.copy(messages = listOf(message, next))).record(before))
        val answered = message.copy(id = id("a"), fromHuman = true)
        val renewed = item.copy(conversation = thread.copy(messages = listOf(message, answered, next))).record(before)
        assertNotEquals(before.stretch, renewed.stretch)
        assertFalse(renewed.dismissed || renewed.alerted || renewed.removed)
        assertNotEquals(before.stretch, item.copy(conversation = thread.copy(changedAt = 2)).record(before).stretch)
    }

    @Test fun isolateApprovalSessionAndKind() {
        val first = WaitingItem(goblin, request = request)
        assertNotEquals(item.waitKey, first.waitKey)
        assertNotEquals(first.waitKey, first.copy(request = request.copy(approval = "b")).waitKey)
        assertNotEquals(first.waitKey, first.copy(goblin = goblin.copy(id = id("other"))).waitKey)
        assertNotEquals(digest("x", "yz"), digest("xy", "z"))
    }

    @Test fun decisionsNeedSafeContextAndCompleteContent() {
        assertTrue(shade(item).quick(1f, 400))
        assertEquals(message.options, shade(item).choices(1f))
        assertTrue(shade(item.copy(conversation = thread.copy(messages = listOf(message.copy(
            options = listOf("Yes", "A much longer option")))))).choices(1f).isEmpty())
        assertFalse(shade(item).quick(2f, 400))
        assertFalse(shade(item).quick(1f, 320))
        assertFalse(shade(item).copy(status = "Unconfirmed").quick(1f, 400))
        assertFalse(shade(item.copy(goblin = goblin.copy(agentName = "a\u202eb"))).quick(1f, 400))
        assertFalse(shade(item.copy(conversation = thread.copy(messages = listOf(
            message.copy(options = listOf("Go\u200b")))))).quick(1f, 400))
        assertTrue(shade(WaitingItem(goblin, request = request)).quick(1f, 400))
        assertFalse(shade(WaitingItem(goblin, request = request.copy(kind = RequestKind.HOST_COMMAND,
            command = CommandPreview("/", "10", emptyList())))).quick(1f, 400))
    }

    @Test fun incidentalUpdatesKeepTheActionButChangesToTheAskDoNot() {
        val raid = Raid(id("r"), "work", false, 1)
        val member = goblin.copy(raid = raid)
        val changed = member.copy(activity = Activity.WORKING, raid = raid.copy(memberCount = 3))
        val first = item.copy(goblin = member)
        val next = first.copy(goblin = changed, conversation = thread.copy(unread = true,
            messages = listOf(message.copy(read = true, unread = true))))
        assertTrue(shade(first).sameDisplay(shade(next)))
        assertFalse(shade(first).sameDisplay(shade(next).copy(instance = "i2")))
        assertFalse(shade(first).sameDisplay(shade(next.copy(conversation =
            thread.copy(messages = listOf(message.copy(body = "Changed")))))))
        val grant = WaitingItem(member, request = request)
        assertTrue(shade(grant).sameDisplay(shade(grant.copy(goblin = changed))))
        assertFalse(shade(grant).sameDisplay(shade(grant.copy(request = request.copy(approval = "b")))))
        assertFalse(shade(grant).sameDisplay(shade(grant.copy(goblin = member.copy(branch = "new")))))
    }

    @Test fun coverageIsSilentAndPermissionIsDistinctFromAllChannelsOff() {
        val all = Category.entries.toSet()
        assertEquals("", AlertSettings(true, all - Category.COVERAGE).key)
        assertEquals(listOf(Category.SUMMARY), AlertSettings(true, all - Category.SUMMARY).disabled)
        assertNotEquals(AlertSettings(false, emptySet()).key, AlertSettings(true, emptySet()).key)
        assertEquals(AlertSettings(true, all - Category.REQUESTS).key,
            AlertSettings(true, all - Category.REQUESTS - Category.COVERAGE).key)
    }

    @Test fun correctionsOnlyRetryOlderVisibleVersionsAndBoundRetries() {
        val corrections = NotificationCorrections<String>()
        corrections.track("gone", "a", "dismissed")
        corrections.track("current", "b", "current")
        corrections.track("pending", "c", "sending")
        corrections.track("pending", "d", "refused")
        val shown: Map<String?, String?> = mapOf("current" to "b", "pending" to null)
        repeat(3) { assertEquals("pending" to "refused", corrections.next(shown)) }
        assertNull(corrections.next(shown))
        corrections.track("pending", "e", "changed")
        corrections.cancel("pending")
        assertNull(corrections.next(shown))
    }
}
