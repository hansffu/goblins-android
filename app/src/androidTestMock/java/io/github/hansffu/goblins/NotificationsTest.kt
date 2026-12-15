package io.github.hansffu.goblins

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.conversation.ConversationViewModel
import io.github.hansffu.goblins.conversation.ThreadPage
import io.github.hansffu.goblins.conversation.route
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.notifications.*
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.persistence.SavedHost
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*

class NotificationsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as GoblinsApplication
    private val store = app.store
    private val system = app.getSystemService(NotificationManager::class.java)
    private val fake = FakeServer { System.currentTimeMillis().toULong() }.apply { seedRequests() }
    private val entry = ServerEntry("shade-" + java.util.UUID.randomUUID(), "qa", "dev", "mock-qa")
    private val page = ThreadPage(entry.id, "i1", "s1", "c1")

    @Before fun setUp() = runBlocking {
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        store.notifications.refresh()
        withTimeout(8000) { store.hosts.first { it != null } }
        store.backend.hosts[entry.label] = fake
        check(store.change(null, SavedHost(entry)) == null)
        await { store.manager.overview().hosts.first { it.entry == entry }.waiting.size == 6 }
    }

    @After fun clean() = runBlocking {
        store.change(entry, null)
        await { posted().isEmpty() }
        store.backend.hosts.remove(entry.label)
        Unit
    }

    private fun await(condition: () -> Boolean) {
        val completed = runBlocking { withTimeoutOrNull(8000) {
            while (!condition()) delay(100)
            true
        } }
        Assert.assertTrue("Posted ${posted().map { it.title() + it.body() }}, sends ${fake.sends}, " +
            "decisions ${fake.decisions}, waiting ${store.manager.overview().waiting.map { it.id }}", completed == true)
    }

    private fun posted() = system.activeNotifications.map { it.notification }
        .filter { it.group == entry.id && it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun Notification.body() = extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    private fun find(title: String) = posted().firstOrNull { title in it.title() }
    private fun Notification.tap(label: String) = actions.single { it.title == label }.actionIntent.send()
    private fun Notification.reply(body: String) {
        val action = actions.single { it.title == "Reply" }
        val data = Intent().putExtra("entry", "untrusted").putExtra("item", "another")
            .putExtra("parent", "forged").putExtra("instance", "wrong").putExtra("goblin", "other")
        RemoteInput.addResultsToIntent(action.remoteInputs, data, Bundle().apply { putCharSequence(REPLY, body) })
        action.actionIntent.send(app, 0, data)
    }

    @Test fun privacyApprovalReplacementAndOpen() {
        await { posted().size == 6 }
        posted().forEach {
            Assert.assertEquals(Notification.VISIBILITY_PRIVATE, it.visibility)
            Assert.assertTrue(it.publicVersion.actions.isNullOrEmpty())
            Assert.assertEquals("A Goblin is waiting on you", it.publicVersion.title())
            Assert.assertTrue(it.actions.all { action -> action.isAuthenticationRequired })
            Assert.assertEquals(Notification.GROUP_ALERT_SUMMARY, it.groupAlertBehavior)
        }
        Assert.assertEquals(listOf("Review"), find("command")!!.actions.map { it.title })
        val before = find("pandoc")!!
        fake.changeRequest("package", replace = true)
        await { find("pandoc")?.contentIntent != before.contentIntent }
        before.tap("Approve")
        await { system.activeNotifications.any { it.notification.body().startsWith("Request changed") } }
        Assert.assertEquals(0, fake.decisions)
        find("forward a port")!!.tap("Deny")
        await { fake.decisions == 1 && find("forward a port") == null }
        runBlocking { store.notifications.opened(page, store.manager.overview().visibleWait(page)!!) }
        await { find("waiting on you") == null }
        Assert.assertEquals(5, store.manager.overview().hosts.single { it.entry == entry }.waiting.size)
        fake.disconnect()
        await { posted().isEmpty() }
        await { posted().size == 4 }
        Assert.assertNull(find("waiting on you"))
    }

    @Test fun staleRemoteInputKeepsTextAndNeverSends() {
        await { find("waiting on you") != null }
        val question = find("waiting on you")!!
        fake.askAgain()
        await { find("waiting on you")?.body()?.contains("migration") == true }
        question.reply("Keep this")
        runBlocking {
            val drafts = withTimeout(8000) { store.notifications.drafts(page).first { it.isNotEmpty() } }
            Assert.assertEquals("Keep this", drafts.single().body)
        }
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun repliesAndUnknownDecisions() {
        await { find("waiting on you") != null }
        find("waiting on you")!!.reply("Looks good")
        await { fake.sends == 1 && find("waiting on you") == null }
        fake.decisionError = -32603
        find("pandoc")!!.tap("Approve")
        await { find("pandoc")?.body()?.startsWith("Unconfirmed") == true }
        Assert.assertEquals(listOf("Open"), find("pandoc")!!.actions.map { it.title })
        fake.changeRequest("package", "withdrawn")
        await { find("pandoc") == null }
        Assert.assertEquals(1, fake.sends)
        Assert.assertEquals(1, fake.decisions)
    }

    @Test fun dismissalSurvivesReconnectionButNotANewWait() {
        await { find("waiting on you") != null }
        val item = find("waiting on you")!!
        item.deleteIntent.send()
        await { find("waiting on you") == null }
        // The old five rows can outlive a new socket connection. Observe
        // withdrawal and restoration before creating a new online wait.
        fake.disconnect()
        await { posted().isEmpty() }
        await { posted().size == 5 }
        Assert.assertNull(find("waiting on you"))
        fake.setBlocking("c1", false)
        await { store.manager.overview().waiting.none { it.id == ItemId(entry.id, "c1") } }
        fake.setBlocking("c1", true)
        await { find("waiting on you") != null }
        Assert.assertEquals(Notification.GROUP_ALERT_ALL, find("waiting on you")!!.groupAlertBehavior)
    }

    @Test fun refusalKeepsBothDrafts() {
        await { find("waiting on you") != null }
        val original = Draft(entry.id, page.instance, page.goblin, page.thread, "Earlier")
        runBlocking { store.drafts.save(original) }
        try {
            fake.sendError = -32602
            find("waiting on you")!!.reply("Keep this too")
            await { fake.sends == 1 && store.manager.unconfirmed.value.isEmpty() }
            runBlocking {
                Assert.assertEquals("Keep this too", store.notifications.drafts(page).first().single().body)
                Assert.assertTrue(original in store.drafts.all())
            }
            await { find("waiting on you")?.body()?.contains("Not sent") == true }
            Assert.assertTrue(find("waiting on you")!!.body().contains("earlier draft"))
            Assert.assertEquals(1, fake.sends)
            Assert.assertEquals(0, fake.decisions)
        } finally { runBlocking { store.drafts.remove(original) } }
    }

    @Test fun stoppedConversationDoesNotDismissTheNextWait() {
        await { find("waiting on you") != null }
        val intent = Intent(app, MainActivity::class.java).setAction(OPEN_ITEM)
            .putExtra("entry", page.entry).putExtra("instance", page.instance)
            .putExtra("kind", "conversation").putExtra("goblin", page.goblin).putExtra("item", page.thread)
        ActivityScenario.launch<MainActivity>(intent).use { activity ->
            await { find("waiting on you") == null }
            activity.moveToState(Lifecycle.State.CREATED)
            fake.setBlocking(page.thread, false)
            await { store.manager.overview().visibleWait(page) == null }
            fake.askAgain()
            fake.setBlocking(page.thread, true)
            await { find("waiting on you")?.body()?.contains("migration") == true }
            Assert.assertEquals(Notification.GROUP_ALERT_ALL, find("waiting on you")!!.groupAlertBehavior)
            store.manager.reconnect(entry.id)
            await { fake.connections >= 2 && find("waiting on you")?.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY }
            activity.moveToState(Lifecycle.State.RESUMED)
            await { find("waiting on you") == null }
            Assert.assertNotNull(store.manager.overview().visibleWait(page))
        }
    }

    @Test fun incidentalActivityKeepsCapturedApprovalValid() {
        await { find("pandoc") != null }
        val before = find("pandoc")!!
        fake.refreshActivity("s2")
        await { store.manager.overview().goblins.any {
            it.id == ItemId(entry.id, "s2") && it.activity == Activity.WORKING
        } }
        Assert.assertEquals(before.contentIntent, find("pandoc")!!.contentIntent)
        before.tap("Approve")
        await { fake.decisions == 1 && find("pandoc") == null }
    }

    @Test fun blankRemoteInputCannotCreateADraftOrClaimOneWasSaved() {
        await { find("waiting on you") != null }
        val before = find("waiting on you")!!
        fake.askAgain()
        await { find("waiting on you")?.body()?.contains("migration") == true }
        before.reply("  ")
        before.reply("Original target")
        runBlocking {
            val drafts = withTimeout(8000) { store.notifications.drafts(page).first { it.isNotEmpty() } }
            Assert.assertEquals("Original target", drafts.single().body)
            Assert.assertEquals("m1", drafts.single().parent)
        }
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun recoveredReplyMovesOnceWithoutOverwritingAnEdit() {
        val model = ConversationViewModel(store.manager, store.drafts)
        await { model.uiState.value.ready }
        val earlier = Draft(page.entry, page.instance, page.goblin, page.thread, "Earlier")
        runBlocking { store.notifications.keepExisting(earlier.copy(body = "Recovered")) }
        val reply = runBlocking { store.notifications.drafts(page).first().single() }
        instrumentation.runOnMainSync {
            val before = model.draft(page)
            model.edit(earlier)
            model.recover(before, reply, "m1", store.notifications)
        }
        runBlocking {
            await { runBlocking { earlier in store.drafts.all() } }
            Assert.assertEquals(listOf(reply), store.notifications.drafts(page).first())
        }
        instrumentation.runOnMainSync { model.recover(earlier, reply, "m1", store.notifications) }
        runBlocking {
            val saved = withTimeout(8000) {
                store.notifications.drafts(page).first { it.size == 1 && it[0].body == "Earlier" }
            }
            Assert.assertEquals("Recovered", store.drafts.all().single { it.route == page }.body)
            Assert.assertNotEquals(reply.token, saved.single().token)
        }
    }

    @Test fun obsoleteTokenKeepsOriginalDestinationWithoutDispatch() {
        val host = store.manager.overview().hosts.single { it.entry == entry }
        val question = host.waiting.single { it.conversation != null }
        val old = Shade(app).item(ShadeItem(question, entry.label, page.instance, "obsolete"),
            "prior-process", false, true)
        old.reply("Keep after restart")
        runBlocking {
            val saved = withTimeout(8000) { store.notifications.drafts(page).first { it.isNotEmpty() } }
            Assert.assertEquals("Keep after restart", saved.single().body)
            Assert.assertEquals("m1", saved.single().parent)
        }
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun mutedCatchUpGroupsSilentlyWithoutMutingANewOnlineQuestion() {
        val shade = Shade(app)
        val group = requireNotNull(serverGroup(listOf(Category.REQUESTS, Category.QUESTIONS), false))
        val summary = shade.summary(entry, group, catchUp = true)
        Assert.assertEquals(entry.id, summary.group)
        Assert.assertEquals(Category.QUESTIONS.name, summary.channelId)
        Assert.assertTrue(summary.flags and Notification.FLAG_GROUP_SUMMARY != 0)
        Assert.assertTrue(summary.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        Assert.assertEquals(Notification.GROUP_ALERT_CHILDREN, summary.groupAlertBehavior)
        val host = store.manager.overview().hosts.single { it.entry == entry }
        val question = host.waiting.single { it.conversation != null }
        val row = ShadeItem(question, entry.label, page.instance, "online")
        val child = shade.item(row, "new", alert = true, grouped = true)
        Assert.assertEquals(summary.group, child.group)
        Assert.assertEquals(Notification.GROUP_ALERT_ALL, child.groupAlertBehavior)
        Assert.assertEquals(0, child.flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    @Test fun singleDiscoveryAlertsOnceThenRestoresSilently() {
        fun header() = system.activeNotifications.find { it.tag == "group:${entry.id}" }?.notification
        await { posted().size == 6 }
        val host = store.manager.overview().hosts.single { it.entry == entry }
        host.waiting.mapNotNull { it.request }.forEach { fake.changeRequest(it.id.remote, remove = true) }
        await { posted().size == 1 && header()?.title()?.startsWith("1 thing waiting") == true }
        Assert.assertNotNull(find("waiting on you"))
        fake.disconnect()
        await { posted().isEmpty() }
        fake.setBlocking("c1", false)
        fake.askAgain()
        fake.setBlocking("c1", true)
        await { find("waiting on you")?.body()?.contains("migration") == true && header() != null }
        Assert.assertEquals(Notification.GROUP_ALERT_SUMMARY, header()!!.groupAlertBehavior)
        Assert.assertEquals(Notification.GROUP_ALERT_SUMMARY, posted().single().groupAlertBehavior)
        fake.disconnect()
        await { posted().isEmpty() && header() == null }
        await { posted().size == 1 }
        Assert.assertEquals(Notification.GROUP_ALERT_CHILDREN, header()!!.groupAlertBehavior)
        Assert.assertTrue(header()!!.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        val restored = posted().single()
        Assert.assertEquals(Notification.GROUP_ALERT_SUMMARY, restored.groupAlertBehavior)
        Assert.assertTrue(restored.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test fun offlineDiscoveryAlertsOnlyThroughSummary() {
        val capture = InstrumentationRegistry.getArguments().getString("captureGroups") == "true"
        await { posted().size == 6 }
        // Separate initial discovery from reconnect and leave the shade
        // available for the external event log and notification dump.
        if (capture) {
            Thread.sleep(15_000)
            android.util.Log.i("GoblinsGrouping", "disconnecting QA")
        }
        fake.disconnect()
        await { posted().isEmpty() }
        fake.askAgain("c2")
        fake.setBlocking("c2", true)
        await { posted().size == 7 }
        val summary = system.activeNotifications.single { it.tag == "group:${entry.id}" }.notification
        Assert.assertEquals(Notification.GROUP_ALERT_SUMMARY, summary.groupAlertBehavior)
        Assert.assertTrue(summary.title().startsWith("7 things waiting"))
        if (capture) Thread.sleep(6_000)
        Assert.assertTrue(posted().all { it.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY })
    }

    @Test fun coverageFollowsUnavailableServerWithoutItemContent() {
        fun coverage() = system.activeNotifications.find { it.tag == "coverage" }?.notification
        val offline = store.hosts.value!!.single { it.id == "build" }
        await { coverage()?.title()?.contains("build-box") == true }
        Assert.assertEquals(Category.COVERAGE.name, coverage()!!.channelId)
        Assert.assertTrue(coverage()!!.actions.isNullOrEmpty())
        try {
            runBlocking { check(store.change(offline.entry(), null) == null) }
            await { coverage() == null }
        } finally {
            runBlocking { check(store.change(null, offline) == null) }
        }
        await { coverage() != null }
    }

    @Test fun templates() {
        val shade = Shade(app)
        val host = store.manager.overview().hosts.first { it.entry == entry }
        val question = host.waiting.single { it.conversation != null }
        val thread = question.conversation!!
        val row = ShadeItem(question.copy(conversation = thread.copy(messages = listOf(
            thread.latest!!.copy(options = listOf("Yes", "No"))))), "qa", "i1", "preview")
        val variants = listOf(row, row.copy(status = "Sending your reply…", sending = true),
            row.copy(status = "Unconfirmed · Open to check before trying again."),
            row.copy(status = "Not sent. Your reply is saved as a draft in the conversation."))
        val capture = InstrumentationRegistry.getArguments().getString("shadeScreenshots") == "true"
        val automation = instrumentation.uiAutomation
        val original = Intent().putExtra("noticeTitle", "lead’s question").putExtra("noticeHost", row.host)
            .putExtra("noticeContext", row.context).putExtra("noticeIcon", R.drawable.notice_question)
        val examples = variants.mapIndexed { index, value -> shade.item(value, "preview$index", false, false) } +
            shade.stale(original, Category.QUESTIONS, "Already answered", false)
        val wrapped = row.copy(host = "hansf-desktop", item = row.item.copy(goblin =
            row.item.goblin.copy(branch = "feature/navigation")))
        val long = wrapped.copy(host = "long-name-".repeat(25))
        val extra = listOf(shade.item(wrapped, "wrapped", false, false),
            shade.item(long, "long", false, false),
            shade.stale(original, Category.QUESTIONS, "lead wrote again, so your reply wasn’t sent", true))
        Assert.assertEquals("lead’s question", extra.last().title())
        Assert.assertEquals("qa", extra.last().extras.getString(Notification.EXTRA_SUB_TEXT))
        Assert.assertTrue(extra.last().publicVersion.actions.isNullOrEmpty())
        Assert.assertEquals(listOf("Open"), examples[2].actions.map { it.title })
        Assert.assertEquals(listOf("Open"), extra[1].actions.map { it.title })
        Assert.assertEquals(0L, extra.last().timeoutAfter)
        if (shade.scale <= 1f && shade.width >= 360) {
            Assert.assertTrue(examples.first().actions.any { it.title == "Reply" })
        }
        Assert.assertTrue(examples[1].actions.isNullOrEmpty())
        Assert.assertEquals(600_000L, examples.last().timeoutAfter)
        Assert.assertEquals(0L, examples[2].timeoutAfter)
        if (capture) {
            fun statusBar(command: String) {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    automation.executeShellCommand("cmd statusbar $command")).use { it.readBytes() }
            }
            try {
                system.cancelAll()
                val both = shade.item(row.copy(status =
                    "Not sent. Saved next to your earlier draft. Choose one in the conversation."), "both", false, false)
                (examples + extra + both).forEachIndexed { index, notice ->
                    statusBar("collapse")
                    Thread.sleep(650)
                    system.notify(100 + index, notice)
                    await { system.activeNotifications.any { it.id == 100 + index } }
                    statusBar("expand-notifications")
                    Thread.sleep(1400)
                    File(app.cacheDir, "shade-$index.png").outputStream().use {
                        automation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                    system.cancel(100 + index)
                }
            } finally {
                statusBar("collapse")
            }
        }
    }
}
