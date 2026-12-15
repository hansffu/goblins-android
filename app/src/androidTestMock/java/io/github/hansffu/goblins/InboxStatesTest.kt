package io.github.hansffu.goblins

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.home.HomeLinks
import io.github.hansffu.goblins.home.HomeScreen
import io.github.hansffu.goblins.home.SearchScreen
import io.github.hansffu.goblins.inbox.InboxLinks
import io.github.hansffu.goblins.inbox.InboxScreen
import io.github.hansffu.goblins.inbox.InboxViewModel
import io.github.hansffu.goblins.persistence.ActionDatabase
import io.github.hansffu.goblins.persistence.InboxActions
import io.github.hansffu.goblins.sync.ConnectionManager
import io.github.hansffu.goblins.ui.components.Tabs
import io.github.hansffu.goblins.ui.theme.palette
import java.io.File
import kotlinx.coroutines.*
import org.junit.*

class InboxStatesTest {
    @get:Rule val compose = createComposeRule()
    private val entry = ServerEntry("desk", "hansf-desktop", "dev")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fake = FakeServer { System.currentTimeMillis().toULong() }.apply { seedOverview(true) }
    private val actions = MemoryActions()
    private val manager = ConnectionManager(scope, ServerStore { listOf(entry) }, actions) { fake.connect() }
    private val model = InboxViewModel(manager)
    private val current = mutableStateOf<Overview?>(null)
    private val search = mutableStateOf(false)
    private val home = mutableStateOf(false)

    @After fun stop() { manager.close(); scope.cancel() }

    private fun mount(double: Boolean = false, initialLabel: String = "Questions 2") {
        compose.setContent {
            val live by manager.connections.collectAsState()
            val state = current.value ?: Overview(listOf(entry), live)
            MaterialTheme(colorScheme = palette) {
                Surface(Modifier.fillMaxSize(), color = palette.background) {
                    Column(Modifier.safeDrawingPadding()) {
                        Box(Modifier.weight(1f)) {
                            val density = LocalDensity.current
                            CompositionLocalProvider(LocalDensity provides if (double) Density(density.density, 2f) else density) {
                                val back = {}
                                when {
                                    search.value -> SearchScreen(state, back, {}, {}, {})
                                    home.value -> HomeScreen(state, HomeLinks({})) {}
                                    else -> InboxScreen(state, model, InboxLinks({}))
                                }
                            }
                        }
                        Tabs(!home.value, state) {}
                    }
                }
            }
        }
        await(initialLabel)
    }

    private fun await(label: String, timeout: Long = 8000) = compose.waitUntil(timeout) {
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(label: String) = compose.onNodeWithText(label).performClick()
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("inboxScreenshots") != "true") return
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        compose.waitForIdle()
        val bitmap = if (name == "new-message") {
            android.os.SystemClock.sleep(350)
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        } else compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "inbox-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun restoreUnconfirmedFromRoom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, ActionDatabase::class.java).build()
        try {
            val send = Send(ItemId("desk", "key"), ItemId("desk", "s2"), "reply", "c1", "m1")
            InboxActions(db.operations()).record(send)
            val recovered = InboxActions(db.operations()).apply { restore() }
            Assert.assertEquals(send, recovered.outstanding.value[send.operation])
            ConnectionManager(scope, ServerStore { listOf(entry) }, recovered) { fake.connect() }.use { restored ->
                compose.waitUntil(5000) { restored.overview().waiting.size == 3 }
                val item = restored.overview().waiting.first()
                Assert.assertTrue(item.matches(send))
                Assert.assertEquals(Outcome.Rejected, runBlocking { restored.act("i1", item, "reply") })
                Assert.assertEquals(0, fake.sends)
            }
            recovered.resolve(send)
            val resolved = InboxActions(db.operations()).apply { restore() }
            Assert.assertTrue(resolved.outstanding.value.isEmpty())
            Assert.assertTrue(resolved.hasUsed(send.operation))
            resolved.record(send.copy(operation = ItemId("desk", "another")))
            resolved.retainEntries(emptyList())
            Assert.assertTrue(resolved.outstanding.value.isEmpty())
            Assert.assertTrue(db.operations().pending().isEmpty())
        } finally { db.close() }
    }

    @Test fun pickSendAnsweredAndDone() {
        mount()
        tap("Questions 2")
        compose.onNodeWithText("3 need you overall").assertIsDisplayed()
        capture("questions")
        compose.onAllNodesWithText("Send")[0].assertIsNotEnabled()
        tap("SQLite in-memory")
        compose.onAllNodesWithText("Send")[0].assertIsEnabled().performClick()
        await("ANSWERED", 950)
        compose.onNodeWithText("Already answered").assertDoesNotExist()
        compose.onNodeWithText("ANSWERED").performScrollTo()
        capture("answered")
        tap("Done")
        await("You answered: SQLite in-memory")
        capture("done")
        tap("Done")
        tap("Host requests 1")
        capture("requests")
        compose.onNodeWithContentDescription("Deny Package pandoc for test-runner").performClick()
        await("Host requests 0", 950)
        compose.onNodeWithText("Already decided").assertDoesNotExist()
        tap("Done")
        await("✕ Denied")
        capture("decisions")
    }

    @Test fun sendEditedDraftAfterNewMessage() {
        mount()
        tap("SQLite in-memory")
        fake.askAgain()
        await("Edit")
        tap("Edit")
        compose.onNode(hasSetTextAction()).performTextReplacement("Migration too")
        compose.onAllNodesWithText("Send")[0].performClick()
        await("ANSWERED")
        tap("Done")
        await("You answered: Migration too")
        Assert.assertEquals(1, fake.sends)
    }

    @Test fun newMessageDiscardsStaleOptions() {
        mount()
        tap("SQLite in-memory")
        fake.askAgain()
        await("Send as written")
        capture("new-message")
        tap("Discard")
        compose.onNodeWithText("SQLite in-memory").assertDoesNotExist()
        compose.onAllNodesWithText("Send")[0].assertIsNotEnabled()
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun rejectionAndUnknown() {
        mount()
        fake.sendError = -32009
        tap("SQLite in-memory")
        compose.onAllNodesWithText("Send")[0].performClick()
        await("Not sent. Try again.")
        capture("failed")
        fake.sendError = -32603
        compose.onAllNodesWithText("Send")[0].performClick()
        await("◷ Unconfirmed")
        capture("unconfirmed")
        Assert.assertEquals(2, fake.sends)
        fake.askAgain()
        await("Yes")
        compose.onNodeWithText("◷ Unconfirmed").assertDoesNotExist()
        tap("Yes")
        compose.onAllNodesWithText("Send")[0].assertIsEnabled()
        capture("new-after-unknown")
    }

    @Test fun emptyStatesAndHome() {
        mount()
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        fun show(c: Connection?) {
            current.value = if (c == null) Overview(emptyList(), emptyMap())
                else Overview(listOf(entry), mapOf(entry.id to c))
        }
        show(Connection.Connecting())
        await("Connecting to your Hosts…")
        compose.mainClock.advanceTimeBy(420)
        capture("connecting")
        show(Connection.Offline)
        await("No Servers connected")
        capture("offline")
        show(null)
        await("Add Host")
        capture("no-entries")
        show(live.copy(conversations = emptyList(), requests = emptyList()))
        await("Nothing waiting on hansf-desktop")
        capture("empty")
        val agent = live.conversations.first().goblin
        home.value = true
        show(live.copy(conversations = live.conversations.map { it.copy(goblin = agent) },
            requests = live.requests.map { it.copy(goblin = agent) }))
        await("2 questions")
        compose.onNode(hasText("2 questions") and hasText("1 Host request")).assertIsDisplayed()
        capture("multi")
    }

    @Test fun goblinNamedYou() {
        mount()
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        val thread = live.conversations.first()
        val question = thread.messages.first().copy(body = "**Done**, merged", options = listOf("Approve"))
        current.value = Overview(listOf(entry), mapOf(entry.id to live.copy(
            goblins = live.goblins.map { if (it.id == thread.goblin) it.copy(agentName = "You") else it },
            requests = emptyList(), conversations = listOf(thread.copy(messages = listOf(question))))))
        await("Goblin · You")
        compose.onNodeWithText("**Done**, merged").assertIsDisplayed()
        capture("named-you")
        tap("Approve")
        Assert.assertEquals(0, fake.sends)
        home.value = true
        compose.waitForIdle()
        compose.onNodeWithText("Goblin · You").performScrollTo()
        capture("home-you")
    }

    @Test fun longNameAndOriginAtDoubleSize() {
        mount(double = true)
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        val first = live.conversations.first()
        val name = "api-refactor-with-a-long-agent-name"
        current.value = Overview(listOf(entry), mapOf(entry.id to live.copy(
            goblins = live.goblins.map { if (it.id == first.goblin) it.copy(agentName = name) else it },
            conversations = live.conversations)))
        await(name)
        capture("long")
        val overflow = mutableListOf<String>()
        for (label in listOf(name, entry.label, "› goblins", "· release-2-4")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onAllNodesWithText(label, useUnmergedTree = true).onFirst().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            // FlowRow can reuse a paragraph measured at the full row width for a
            // narrower child. Check the drawn lines against the actual child bounds.
            val last = layout.lineCount - 1
            val visibleEnd = layout.getLineEnd(last, visibleEnd = true)
            if (layout.didOverflowHeight || visibleEnd != layout.layoutInput.text.length)
                overflow += "$label ends at $visibleEnd of ${layout.layoutInput.text.length}, size ${layout.size}"
            for (line in 0..last) {
                val left = layout.getLineLeft(line)
                val right = layout.getLineRight(line)
                if (layout.isLineEllipsized(line) || left < 0f || right > layout.size.width)
                    overflow += "$label line $line spans $left to $right, size ${layout.size}"
            }
        }
        Assert.assertTrue(overflow.joinToString(), overflow.isEmpty())
    }

    @Test fun read() {
        mount()
        val thread = manager.overview().conversations.first()
        manager.markRead("i1", thread)
        await("Read")
        compose.onNodeWithText("BLOCKING ON YOU · 3").assertIsDisplayed()
        capture("read")
    }

    @Test fun coldInboxHidesIncompleteCounts() {
        compose.waitUntil(8000) { manager.overview().waiting.size == 3 }
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        val cold = live.copy(mailbox = MailboxFreshness.LOADING, conversations = emptyList(), requests = emptyList())
        current.value = Overview(listOf(entry), mapOf(entry.id to cold))
        mount(initialLabel = "Questions")
        compose.onNodeWithText("Host requests").assertExists()
        compose.onNodeWithText("Updating Inbox…").assertExists()
        compose.onNodeWithText("BLOCKING ON YOU", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("inbox-badge", useUnmergedTree = true).assertDoesNotExist()
        capture("cold")
        current.value = null
        await("Questions 2")
        compose.onNodeWithText("BLOCKING ON YOU · 3").assertExists()
    }

    @Test fun refreshDoesNotInferMissingConversations() {
        mount()
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        fun show(snapshot: Connection.Live) {
            current.value = Overview(listOf(entry), mapOf(entry.id to snapshot))
            compose.waitForIdle()
        }
        val heading = compose.onNodeWithText("BLOCKING ON YOU · 3")
        val option = compose.onNodeWithText("SQLite in-memory")
        option.performScrollTo().performClick()
        val send = compose.onAllNodesWithText("Send")[0]
        val positions = listOf(heading, option, send).map { it.getUnclippedBoundsInRoot() }
        capture("current")
        repeat(3) {
            show(live.copy(mailbox = MailboxFreshness.STALE))
            compose.onNodeWithText("Updating Inbox…").assertDoesNotExist()
            send.assertIsNotEnabled()
            Assert.assertEquals(positions, listOf(heading, option, send).map { it.getUnclippedBoundsInRoot() })
            if (it == 0) capture("stale")
            show(live)
            send.assertIsEnabled()
            Assert.assertEquals(positions, listOf(heading, option, send).map { it.getUnclippedBoundsInRoot() })
        }
        val loading = live.copy(mailbox = MailboxFreshness.LOADING, conversations = emptyList())
        show(loading)
        compose.onNodeWithText("Questions").assertExists()
        compose.onNodeWithText("Host requests 1").assertExists()
        compose.onNodeWithText("BLOCKING ON YOU", substring = true).assertDoesNotExist()
        capture("loading")
        compose.onNodeWithText("Updating Inbox…").assertExists()
        compose.onNodeWithText("Conversation unavailable").assertDoesNotExist()
        compose.onNodeWithText("Nothing waiting", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("inbox-badge", useUnmergedTree = true).assertDoesNotExist()
        show(live)
        heading.assertExists()
        search.value = true
        show(loading)
        compose.onNode(hasSetTextAction()).performTextInput("zznomatch")
        compose.onNodeWithText("Searching…").assertExists()
        capture("search-loading")
        show(live.copy(mailbox = MailboxFreshness.STALE))
        compose.onNodeWithText("No matches on connected Hosts").assertExists()
        capture("search-empty")
    }

    @Test fun reblockedAndDoneHistory() {
        mount()
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        val first = live.conversations.first()
        val question = first.messages.single()
        val now = System.currentTimeMillis()
        val reply = Message(ItemId("desk", "a1"), "SQLite in-memory", true, now - 60000, parent = question.id.remote)
        val followup = question.copy(id = ItemId("desk", "q2"), body = "Test the migration?", createdAt = now - 40000)
        val last = reply.copy(id = ItemId("desk", "a2"), body = "Yes", createdAt = now - 10000, parent = "q2")
        val changed = first.copy(changedAt = now, messages = listOf(question, reply, followup, last))
        val decided = live.requests.single().copy(state = "decided", approved = false)
        current.value = Overview(listOf(entry), mapOf(entry.id to live.copy(
            requests = listOf(decided), conversations = listOf(changed))))
        await("api-refactor is waiting on you")
        compose.mainClock.advanceTimeBy(3200)
        compose.onNodeWithText("Yes").assertDoesNotExist()
        compose.onNodeWithText("Open conversation ›").assertExists()
        capture("reblocked")
        compose.onNodeWithText("Done").performScrollTo().assertIsDisplayed().performClick()
        await("You answered: Yes")
        compose.onNodeWithText("You answered: SQLite in-memory").assertExists()
        compose.onNodeWithText("Time unknown").assertExists()
        capture("done-twice")
        compose.onNodeWithText("✕ Denied").performScrollTo()
        capture("done-last")
    }

    @Test fun firstLocalThenRemoteAnswerInSameConversation() {
        mount()
        tap("SQLite in-memory")
        compose.onAllNodesWithText("Send")[0].performClick()
        await("ANSWERED", 950)
        fake.askAgain()
        await("Yes")
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        val thread = live.conversations.first()
        val other = Message(ItemId("desk", "other"), "No", true, System.currentTimeMillis(),
            parent = thread.latest!!.id.remote)
        val answered = thread.copy(messages = thread.messages + other)
        current.value = Overview(listOf(entry), mapOf(entry.id to live.copy(
            conversations = listOf(answered) + live.conversations.drop(1))))
        await("Already answered")
        capture("outside-answer")
        compose.mainClock.advanceTimeBy(3100)
        await("ANSWERED")
        capture("outside-settled")
    }

    @Test fun handledElsewhere() {
        mount()
        tap("Host requests 1")
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        current.value = Overview(listOf(entry), mapOf(entry.id to live.copy(
            requests = live.requests.map { it.copy(state = "withdrawn") })))
        await("Withdrawn")
        capture("leaving")
        compose.mainClock.advanceTimeBy(3100)
        compose.onNodeWithText("Withdrawn").assertDoesNotExist()
    }
}
