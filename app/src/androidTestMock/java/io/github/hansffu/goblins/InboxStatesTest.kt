package io.github.hansffu.goblins

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.conversation.ThreadPage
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
import io.github.hansffu.goblins.ui.theme.amber
import io.github.hansffu.goblins.ui.theme.lime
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
    private var opened: ThreadPage? = null
    private val home = mutableStateOf(false)

    @After fun stop() { manager.close(); scope.cancel() }

    private fun mount(double: Boolean = false, initialLabel: String = "All 5") {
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
                                    else -> InboxScreen(state, model, InboxLinks({}, {}, { opened = it }, {}))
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

    @Test fun tabBadgeTracksUnreadAndRequests() {
        compose.waitUntil(8000) { manager.overview().waiting.size == 3 }
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        val thread = live.conversations.first { it.status == "open" }
        fun show(unread: Boolean, request: Boolean) {
            val snapshot = live.copy(conversations = listOf(thread.copy(unread = unread)),
                requests = if (request) live.requests else emptyList())
            current.value = Overview(listOf(entry), mapOf(entry.id to snapshot))
        }
        val badge = compose.onNodeWithTag("inbox-badge", useUnmergedTree = true)
        fun checkBadge(description: String, color: androidx.compose.ui.graphics.Color) {
            compose.onNode(hasText("Inbox") and hasClickAction()).assert(hasStateDescription(description))
            val pixels = badge.captureToImage().toPixelMap()
            Assert.assertTrue((0 until pixels.width).any { x ->
                (0 until pixels.height).any { y -> pixels[x, y] == color }
            })
        }
        show(unread = true, request = false)
        mount(initialLabel = "All 1")
        checkBadge("1 unread", lime)
        show(unread = true, request = true)
        checkBadge("1 needs you, 1 unread", amber)
        capture("badge-mixed")
        show(unread = false, request = true)
        checkBadge("1 needs you", amber)
        show(unread = false, request = false)
        badge.assertDoesNotExist()
    }

    @Test fun pickSendOpenAndHistory() {
        mount()
        compose.onNode(hasStateDescription("3 need you, 2 unread")).assertExists()
        compose.onNodeWithText("All 5").assertIsSelected()
        compose.onNodeWithText("Needs you 3").assertExists()
        compose.onNodeWithText("OPEN CONVERSATIONS · 2").assertExists()
        tap("Needs you 3")
        compose.onNodeWithText("Release checklist").assertDoesNotExist()
        compose.onNodeWithText("pandoc").assertExists()
        tap("Conversations 4")
        compose.onNodeWithText("WAITING FOR AN ANSWER · 2").assertIsDisplayed()
        compose.onNodeWithText("pandoc").assertDoesNotExist()
        capture("conversations")
        compose.onAllNodesWithText("Send")[0].assertIsNotEnabled()
        tap("SQLite in-memory")
        compose.onAllNodesWithText("Send")[0].assertIsEnabled().performClick()
        await("You: SQLite in-memory")
        compose.onNodeWithText("Already answered").assertDoesNotExist()
        compose.onNodeWithText("Needs you 2").assertExists()
        compose.onNodeWithText("All 5").assertExists()
        compose.onNodeWithText("Conversations 4").assertIsSelected()
        compose.onNodeWithText("WAITING FOR AN ANSWER · 1").assertExists()
        compose.onNodeWithText("OPEN CONVERSATIONS · 3").performScrollTo()
        compose.onAllNodesWithText("Pool swap + integration tests").assertCountEquals(1)
        capture("open")
        compose.onNodeWithText("You: SQLite in-memory").performScrollTo().performClick()
        Assert.assertEquals(ThreadPage("desk", "i1", "s2", "c1"), opened)
        compose.onNodeWithText("History").performScrollTo().performClick()
        await("No history on hansf-desktop")
        compose.onNodeWithText("Requests 1").performScrollTo().performClick()
        capture("requests")
        compose.onNodeWithContentDescription("Deny Package pandoc for test-runner on hansf-desktop").performClick()
        await("Requests 0")
        compose.onNodeWithText("All 4").assertExists()
        compose.onNodeWithText("Already decided").assertDoesNotExist()
        await("Decided today · 1")
        tap("Decided today · 1")
        compose.onNodeWithText("History").assertIsSelected()
        await("✕ Denied")
        compose.onNodeWithText("qa").assertExists()
        compose.onNodeWithText("release-2-4 › goblins · hansf-desktop").assertExists()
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
        await("You: Migration too")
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
            goblins = live.goblins.map { if (it.id == first.goblin) it.copy(agentName = name, branch = "feature/long-branch") else it },
            conversations = live.conversations)))
        await(name)
        capture("long")
        val overflow = mutableListOf<String>()
        val nameLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(name, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(nameLayouts) }
        Assert.assertTrue(nameLayouts.single().isLineEllipsized(0))
        for (label in listOf("release-2-4 › goblins · hansf-desktop · feature/long-branch", "backend")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onAllNodesWithText(label, useUnmergedTree = true).onFirst().performScrollTo().assertIsDisplayed()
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

    @Test fun outsideRaidShowsFolderWithoutRole() {
        mount()
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        current.value = Overview(listOf(entry), mapOf(entry.id to live.copy(
            goblins = live.goblins.map { it.copy(raid = null) })))
        await("goblins · no raid · hansf-desktop")
        compose.onNodeWithText("backend").assertDoesNotExist()
        compose.onAllNodesWithText("goblins · no raid").assertCountEquals(2)
    }

    @Test fun read() {
        mount()
        val thread = manager.overview().conversations.first()
        manager.markRead("i1", thread)
        compose.waitUntil(5000) { !manager.overview().conversations.first().unread }
        compose.onNodeWithText("Pool swap + integration tests").assert(
            !hasContentDescription("Unread"))
        compose.onNodeWithText("NEEDS YOU · 3").assertIsDisplayed()
        capture("read")
    }

    @Test fun coldInboxHidesIncompleteCounts() {
        compose.waitUntil(8000) { manager.overview().waiting.size == 3 }
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        val cold = live.copy(mailbox = MailboxFreshness.LOADING, conversations = emptyList(), requests = emptyList())
        current.value = Overview(listOf(entry), mapOf(entry.id to cold))
        mount(initialLabel = "Conversations")
        compose.onNodeWithText("Requests").assertExists()
        compose.onNodeWithText("Updating Inbox…").assertExists()
        compose.onNodeWithText("NEEDS YOU", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("inbox-badge", useUnmergedTree = true).assertDoesNotExist()
        capture("cold")
        current.value = null
        await("All 5")
        compose.onNodeWithText("NEEDS YOU · 3").assertExists()
    }

    @Test fun refreshDoesNotInferMissingConversations() {
        mount()
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        fun show(snapshot: Connection.Live) {
            current.value = Overview(listOf(entry), mapOf(entry.id to snapshot))
            compose.waitForIdle()
        }
        val heading = compose.onNodeWithText("NEEDS YOU · 3")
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
        compose.onNodeWithText("Conversations").assertExists()
        compose.onNodeWithText("Requests 1").assertExists()
        compose.onNodeWithText("NEEDS YOU", substring = true).assertDoesNotExist()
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

    @Test fun reblockedAndResolvedHistory() {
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
        compose.onNodeWithText("History").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("You: Yes").assertDoesNotExist()
        compose.onNodeWithText("Time unknown").assertExists()
        current.value = Overview(listOf(entry), mapOf(entry.id to live.copy(
            requests = listOf(decided), conversations = listOf(changed.copy(status = "resolved")))))
        await("✓ Resolved")
        compose.onNodeWithText("You: Yes").assertExists()
        compose.onNodeWithText("You: SQLite in-memory").assertDoesNotExist()
        compose.onAllNodesWithText("Pool swap + integration tests").assertCountEquals(1)
        compose.onNodeWithText("✕ Denied").performScrollTo()
        capture("history")
    }

    @Test fun firstLocalThenRemoteAnswerInSameConversation() {
        mount()
        tap("SQLite in-memory")
        compose.onAllNodesWithText("Send")[0].performClick()
        await("You: SQLite in-memory")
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
        await("You: No")
        capture("outside-settled")
    }

    @Test fun handledElsewhere() {
        mount()
        compose.onNodeWithText("Requests 1").performScrollTo().performClick()
        val live = manager.connections.value.getValue(entry.id) as Connection.Live
        current.value = Overview(listOf(entry), mapOf(entry.id to live.copy(
            requests = live.requests.map { it.copy(state = "withdrawn") })))
        await("Withdrawn")
        capture("leaving")
        compose.mainClock.advanceTimeBy(3100)
        compose.onNodeWithText("Withdrawn").assertDoesNotExist()
    }
}
