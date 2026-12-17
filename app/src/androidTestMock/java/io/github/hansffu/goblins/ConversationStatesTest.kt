package io.github.hansffu.goblins

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.conversation.*
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.home.search
import io.github.hansffu.goblins.persistence.*
import io.github.hansffu.goblins.sync.ConnectionManager
import io.github.hansffu.goblins.ui.components.Tabs
import io.github.hansffu.goblins.ui.theme.palette
import java.io.File
import kotlinx.coroutines.*
import org.junit.*

class ConversationStatesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val entry = ServerEntry("desk", "hansf-desktop", "dev")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fake = FakeServer { System.currentTimeMillis().toULong() }.apply { seedOverview(true) }
    private val actions = MemoryActions()
    private val manager = ConnectionManager(scope, ServerStore { listOf(entry) }, actions) { fake.connect() }
    private var sending by mutableStateOf<Draft?>(null)
    private val model = ConversationViewModel(manager)
    private val profile = Profile("desk", "i1", "s2")
    private val page = profile.thread("c1")
    private val create = NewThread("desk", "i1", "s2")
    private var screen by mutableStateOf<Any>(page)
    private var fixture by mutableStateOf<Connection.Live?>(null)
    private var large by mutableStateOf(false)
    private val live get() = manager.overview().hosts.single().live!!

    @After fun stop() { manager.close(); scope.cancel() }

    private fun mount(initial: Any = page) {
        screen = initial
        compose.waitUntil(8000) { manager.overview().waiting.size == 3 }
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        compose.setContent {
            val states by manager.connections.collectAsState()
            val overview = Overview(listOf(entry), fixture?.let { mapOf(entry.id to it) } ?: states)
            val back = { screen = profile }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides if (large) Density(density.density, 2f) else density) {
                MaterialTheme(colorScheme = palette) {
                    Surface(Modifier.fillMaxSize(), color = palette.background) {
                        Column(Modifier.safeDrawingPadding()) {
                            Box(Modifier.weight(1f)) {
                                when (val route = screen) {
                                    is Profile -> GoblinScreen(overview, back, route, model, { screen = it }, { screen = it }, { screen = it }, { screen = it }, {})
                                    is ThreadPage -> ConversationScreen(overview, back, route, model, { screen = it }, ui = model.uiState.collectAsState().value.let { state ->
                                        sending?.let { state.copy(sending = mapOf(page to it)) } ?: state
                                    })
                                    is NewThread -> NewConversation(overview, back, route, model) { screen = it }
                                }
                            }
                            if (WindowInsets.ime.getBottom(LocalDensity.current) == 0 || screen is Profile)
                                Tabs(false, overview) {}
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String, dialog: Boolean = false) {
        if (InstrumentationRegistry.getArguments().getString("conversationScreenshots") != "true") return
        compose.waitForIdle()
        val runner = InstrumentationRegistry.getInstrumentation()
        val bitmap = if (dialog) {
            android.os.SystemClock.sleep(350)
            runner.uiAutomation.takeScreenshot()
        } else compose.onRoot().captureToImage().asAndroidBitmap()
        File(runner.targetContext.cacheDir, "chat-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun text(label: String) = compose.onNodeWithText(label)
    private fun tap(label: String) = text(label).performScrollTo().performClick()
    private fun await(label: String) = compose.waitUntil(8000) {
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun icon(name: String) = compose.onNodeWithContentDescription(name).performClick()

    @Test fun answerAndResolve() {
        mount()
        text("release-2-4 › goblins").assertIsDisplayed()
        text("backend").assertIsDisplayed()
        text("Send answer").assertIsNotEnabled()
        capture("question")
        large = true
        capture("question-2x")
        text("SQLite in-memory").performScrollTo()
        capture("options-2x")
        large = false
        icon("Resolve")
        capture("resolve-confirm", true)
        text("Cancel").performClick()
        tap("SQLite in-memory")
        Assert.assertEquals(0, fake.sends)
        capture("picked")
        tap("Send answer")
        await("You answered: SQLite in-memory")
        text("Send answer").assertDoesNotExist()
        capture("answered")
        icon("Resolve")
        await("Reopen")
        capture("resolved")
        text("Reopen").performClick()
        compose.waitUntil(5000) { live.conversations.first().status == "open" }
    }

    @Test fun selectedAnswerStaysVisibleButCannotSendWhileStale() {
        mount()
        val snapshot = live
        fixture = snapshot
        tap("SQLite in-memory")
        val answer = text("Send answer").performScrollTo().assertIsEnabled()
        val bounds = answer.getUnclippedBoundsInRoot()
        capture("selected")
        fixture = snapshot.copy(mailbox = MailboxFreshness.STALE)
        answer.assertIsNotEnabled()
        Assert.assertEquals(bounds, answer.getUnclippedBoundsInRoot())
        capture("selected-stale")
        answer.performTouchInput { click() }
        compose.waitForIdle()
        Assert.assertEquals(0, fake.sends)
        fixture = snapshot
        answer.assertIsEnabled()
        Assert.assertEquals(bounds, answer.getUnclippedBoundsInRoot())
    }

    @Test fun refreshKeepsDraftAndHistoryInPlace() {
        mount()
        val snapshot = live
        fixture = snapshot
        val composer = compose.onNode(hasSetTextAction())
        composer.performClick().performTextInput("Draft reply")
        val send = compose.onNodeWithContentDescription("Send")
        val answer = text("Send answer")
        // Let the keyboard finish resizing the window before measuring the history.
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(400, 5000)
        capture("current", true)
        val bounds = listOf(composer, answer).map { it.getUnclippedBoundsInRoot() }
        repeat(3) {
            fixture = snapshot.copy(mailbox = MailboxFreshness.STALE)
            text("Updating conversation…").assertDoesNotExist()
            composer.assertIsFocused().assertTextContains("Draft reply")
            send.assertIsNotEnabled()
            Assert.assertEquals(bounds, listOf(composer, answer).map { it.getUnclippedBoundsInRoot() })
            if (it == 0) capture("stale", true)
            fixture = snapshot
            send.assertIsEnabled()
            Assert.assertEquals(bounds, listOf(composer, answer).map { it.getUnclippedBoundsInRoot() })
        }
        screen = profile
        fixture = snapshot.copy(mailbox = MailboxFreshness.STALE)
        text("Updating conversations…").assertDoesNotExist()
        capture("goblin-stale")
    }

    @Test fun desktopAnswerWhileDrafting() {
        mount()
        tap("Answer in words")
        compose.onNode(hasSetTextAction()).performTextInput("Use the test database")
        compose.activityRule.scenario.onActivity {
            it.window.insetsController?.hide(android.view.WindowInsets.Type.ime())
        }
        ConnectionManager(scope, ServerStore { listOf(entry) }, MemoryActions()) { fake.connect() }.use { desktop ->
            compose.waitUntil(8000) { desktop.overview().waiting.size == 3 }
            val thread = desktop.overview().conversations.first { it.id.remote == page.thread }
            val result = runBlocking {
                desktop.write(Destination(page.instance, thread.goblin, thread), "SQLite in-memory",
                    thread.activeQuestion()!!.id.remote)
            }
            Assert.assertTrue(result is Delivery.Sent)
        }
        await("Already answered · Draft kept")
        text("Use the test database").assertExists()
        text("Send answer").assertDoesNotExist()
        compose.onNodeWithContentDescription("Remove reply link").assertExists()
        val answered = live
        fixture = answered.copy(mailbox = MailboxFreshness.STALE)
        text("Already answered · Draft kept").assertExists()
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        fixture = null
        capture("handoff")
        large = true
        capture("handoff-2x")
        large = false
        icon("Send")
        await("Send as written")
        capture("handoff-review", true)
        text("Edit").performClick()
        text("Already answered · Draft kept").assertDoesNotExist()
        text("Use the test database").assertExists()
        Assert.assertEquals(1, fake.sends)
    }

    @Test fun draftGuardAndRecovery() {
        mount()
        tap("Answer in words")
        compose.onNode(hasSetTextAction()).performTextInput("Use the test database")
        capture("reply", true)
        large = true
        capture("reply-2x", true)
        large = false
        icon("Remove reply link")
        icon("Back")
        tap("Pool swap + integration tests")
        text("Use the test database").assertExists()
        fake.askAgain()
        await("Yes")
        capture("replacement")
        icon("Send")
        await("Send as written")
        capture("guard", true)
        Assert.assertEquals(0, fake.sends)
        text("Edit").performClick()
        fake.sendError = -32004
        icon("Send")
        await("Retry")
        text("Not sent").performScrollTo().assertIsDisplayed()
        capture("failed")
        fake.sendError = null
        tap("Retry")
        compose.waitUntil(5000) { live.conversations.first().answered }
        Assert.assertEquals(2, fake.sends)
    }

    @Test fun startNew() {
        mount(profile)
        tap("New conversation")
        text("Send").assertIsNotEnabled()
        capture("new")
        large = true
        capture("new-2x")
        large = false
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Status update\nHow is it going?")
        compose.onAllNodes(hasSetTextAction())[1].assertTextContains("Status update").performTextReplacement("Progress")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Any progress?")
        capture("filled")
        large = true
        capture("filled-2x", true)
        compose.onAllNodes(hasSetTextAction())[1].performScrollTo()
        capture("subject-2x", true)
        large = false
        text("Send").performClick()
        compose.waitUntil(5000) { screen is ThreadPage }
        await("Progress")
        text("Any progress?").assertExists()
    }

    @Test fun waitingBadgeAndTerminalConfirmationFollowTheCurrentConnection() {
        mount(profile)
        val snapshot = live
        val busy = snapshot.copy(conversations = emptyList(), requests = emptyList(),
            goblins = snapshot.goblins.map { it.copy(terminalAttached = true) })
        fixture = busy
        text("waiting for input").assertIsDisplayed()
        compose.onNodeWithText("waiting at its Terminal", substring = true).assertDoesNotExist()
        text("Terminal").assertIsEnabled()
        text("New conversation").assertIsEnabled()
        tap("Terminal")
        text("Terminal is open somewhere else").assertIsDisplayed()
        text("Cancel").performClick()
        text("Detach and open").assertDoesNotExist()
        tap("Terminal")
        text("Detach and open").assertIsDisplayed()
        fixture = busy.copy(connectionId = busy.connectionId + 1)
        text("Detach and open").assertDoesNotExist()
    }

    @Test fun profileStates() {
        mount(profile)
        val snapshot = live
        val thread = snapshot.conversations.first()
        val g = snapshot.goblins.first { it.id == thread.goblin }
        val incoming = thread.messages.first()
        val answer = incoming.copy(id = ItemId("desk", "answer"), fromHuman = true, question = false,
            body = "Keep the original errors.", unread = false)
        val answered = thread.copy(id = ItemId("desk", "answered"), subject = "Review API error types",
            messages = listOf(answer))
        val unread = thread.copy(id = ItemId("desk", "unread"), status = "open", subject = "Flaky migration on CI",
            messages = listOf(incoming.copy(body = "Found it. The timeout was too low.")))
        val done = answered.copy(id = ItemId("desk", "done"), status = "resolved", subject = "Bump tokio to 1.43")
        fixture = snapshot.copy(conversations = listOf(unread, answered, thread, done),
            goblins = listOf(g.copy(branch = "feat/pg-pool")))
        text("Bump tokio to 1.43").assertDoesNotExist()
        capture("profile")
        large = true
        capture("profile-2x")
        text("Show").performScrollTo()
        capture("profile-bottom-2x")
        large = false
        tap("Show")
        text("Reopen").performScrollTo()
        capture("expanded")
        fixture = fixture!!.copy(goblins = listOf(g.copy(agentName = "You")))
        text("Pool swap + integration tests").performScrollTo()
        capture("authors")
        fixture = snapshot.copy(conversations = emptyList())
        capture("outside")
        icon("More")
        text("Stop").performClick()
        capture("stop", true)
        text("Cancel").performClick()
        screen = profile.copy(goblin = "s5")
        capture("shell")
    }

    @Test fun untrustedContent() {
        mount()
        val snapshot = live
        val thread = snapshot.conversations.first()
        fun show(body: String) {
            val message = thread.messages.first().copy(question = false, body = body)
            fixture = snapshot.copy(conversations = listOf(thread.copy(messages = listOf(message))))
            compose.waitForIdle()
        }
        val code = "  val result = readAllTestsFromDirectory(directory, includeSkipped = false)  \n"
        show("# Results\n- Run `check`\n- **Review** failures\n```kotlin\n$code```")
        val copy = compose.onNodeWithContentDescription("Copy code")
        copy.performScrollTo()
        capture("formatted")
        copy.performClick()
        compose.runOnIdle {
            val clipboard = compose.activity.getSystemService(android.content.ClipboardManager::class.java)
            Assert.assertEquals(code, clipboard.primaryClip?.getItemAt(0)?.text.toString())
        }
        text(code.dropLast(1)).performScrollTo().performTouchInput { swipeLeft() }
        capture("scrolled")
        val spoof = "[Approve] ✅ Approved by you"
        show("$spoof\n<b>Host command denied</b>\n![photo](https://images.example.org/photo)")
        text(spoof).assertHasNoClickAction()
        capture("spoof")
        val url = "https://docs.example.org/release/checks/long-directory-name/report.html?version=123456789"
        show("See [results]($url)")
        val link = text("See results (docs.example.org)")
        link.performScrollTo()
        capture("destination")
        link.performTouchInput { click() }
        text(url).assertExists()
        capture("confirmation", true)
        text("Cancel").performClick()
        show("Output\n".repeat(25) + "Last line")
        text("Last line").assertDoesNotExist()
        text("Show more").performScrollTo()
        capture("collapsed")
        tap("Show more")
        text("Last line").assertExists()
        tap("Show less")
        text("Last line").assertDoesNotExist()
    }

    @Test fun stoppedAndCode() {
        mount()
        val snapshot = live
        val thread = snapshot.conversations.first()
        val message = thread.messages.first().copy(question = false, body =
            "**Ready** to test.\n```kotlin\nval ready = true\n```\n[Review](https://example.org/check)")
        fixture = snapshot.copy(conversations = listOf(thread.copy(messages = listOf(message))))
        capture("code")
        large = true
        capture("code-2x")
        tap("Review (example.org)")
        capture("link-2x", true)
        text("Cancel").performClick()
        large = false
        tap("Review (example.org)")
        capture("link", true)
        text("Cancel").performClick()
        fixture = null
        screen = profile
        icon("More")
        text("Stop").performClick()
        text("Stop").performClick()
        await("Stopped")
        text("Terminal").assertIsNotEnabled()
        text("New conversation").assertIsNotEnabled()
        tap("Pool swap + integration tests")
        compose.onNodeWithContentDescription("Send").assertDoesNotExist()
        text("Answer in words").assertDoesNotExist()
        text("Send answer").assertDoesNotExist()
        text("SQLite in-memory").assertDoesNotExist()
        capture("stopped")
        large = true
        capture("stopped-2x")
    }

    @Test fun deliveryAndScroll() {
        mount()
        val snapshot = live
        val thread = snapshot.conversations.first()
        fun chat(n: Int) = Message(ItemId("desk", "chat$n"), "Test run $n", true, System.currentTimeMillis(), read = n == 2)
        val service = thread.copy(status = "open", messages = listOf(chat(1), chat(2)))
        fixture = snapshot.copy(conversations = listOf(service))
        actions.record(Send(ItemId("desk", "lost"), thread.goblin, "Check logs", "c1", instance = "i1"))
        compose.runOnIdle { model.edit(model.draft(page).copy(body = "Run again", failed = true)) }
        await("Retry")
        for (label in listOf("Not sent", "Retry", "Edit", "Delete"))
            text(label).assert(hasAnyAncestor(hasTestTag("failed-message")))
        text("Unconfirmed · waiting for the Server").assert(!hasAnyAncestor(hasTestTag("failed-message")))
        checkAnnouncement("Test run 1", "Sent")
        checkAnnouncement("Test run 2", "Read")
        checkAnnouncement("Check logs", "Unconfirmed")
        checkAnnouncement("Run again", "Not sent")
        capture("delivery")
        large = true
        capture("delivery-2x")
        large = false
        tap("Delete")
        compose.runOnIdle { sending = model.draft(page).copy(body = "Please check") }
        capture("sending")
        checkAnnouncement("Please check", "Sending…")
        compose.runOnIdle { sending = null }
        val long = service.copy(messages = (1..20).map(::chat))
        fixture = snapshot.copy(conversations = listOf(long))
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(10)
        fixture = snapshot.copy(conversations = listOf(long.copy(messages = long.messages + chat(21))))
        await("New messages ↓")
        capture("new-messages")
        text("New messages ↓").performClick()
        text("Test run 21").assertIsDisplayed()
    }

    @Test fun migrateDraftAndDispatchAtomically() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "conversation-migration-test.db"
        context.deleteDatabase(name)
        context.openOrCreateDatabase(name, 0, null).use {
            it.execSQL("""CREATE TABLE Operation (`key` TEXT NOT NULL PRIMARY KEY, entry TEXT NOT NULL,
                goblin TEXT NOT NULL, body TEXT NOT NULL, target TEXT, parent TEXT, decision INTEGER,
                approval TEXT, pending INTEGER NOT NULL)""")
            it.execSQL("INSERT INTO Operation VALUES('old','desk','s2','Pending','c1','m1',NULL,NULL,1)")
            it.version = 1
        }
        val db = androidx.room.Room.databaseBuilder(context, ActionDatabase::class.java, name)
            .addMigrations(draftMigration).build()
        try {
            val store = InboxActions(db.operations()).apply { restore() }
            Assert.assertEquals("Pending", store.outstanding.value.values.single().body)
            val draft = Draft("desk", "i1", "s2", "c1", "Hello", parent = "m1", seen = "m1")
            db.drafts().save(draft)
            val unrelated = draft.copy(instance = "i2")
            db.drafts().save(unrelated)
            val restored = ConversationViewModel(manager, db.drafts())
            compose.waitUntil(5000) { restored.uiState.value.ready }
            Assert.assertEquals(draft, restored.draft(page))
            store.record(Send(ItemId("desk", "key"), ItemId("desk", "s2"), "Hello", "c1", "m1", instance = "i1"))
            Assert.assertEquals(listOf(unrelated), db.drafts().all())
            Assert.assertEquals(2, db.operations().pending().size)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun stoppedWhileComposing() {
        mount()
        tap("Answer in words")
        compose.onNode(hasSetTextAction()).performTextInput("Keep this draft")
        val original = live.conversations.first()
        runBlocking { manager.stop(Destination("i1", original.goblin)) }
        await("api-refactor isn't running")
        compose.onNodeWithContentDescription("Send").assertDoesNotExist()
        text("Answer in words").assertDoesNotExist()
        text("Send answer").assertDoesNotExist()
        val draft = model.draft(page)
        Assert.assertEquals("Keep this draft", draft.body)
        Assert.assertEquals(Delivery.NotSent, runBlocking {
            manager.write(Destination("i1", original.goblin, original), draft.body, draft.parent)
        })
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun lostReplySurvivesReconnect() {
        mount()
        fake.dropNextReply = true
        tap("SQLite in-memory")
        tap("Send answer")
        await("Unconfirmed · waiting for the Server")
        manager.reconnect("desk")
        await("You answered: SQLite in-memory")
        text("Unconfirmed · waiting for the Server").assertExists()
        text("Retry").assertDoesNotExist()
        Assert.assertEquals(1, fake.sends)
    }

    private fun checkAnnouncement(body: String, status: String) {
        val description = text(body).fetchSemanticsNode().config[
            androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].single()
        Assert.assertTrue(description, description.startsWith("You, ") && description.contains("$body, $status"))
    }

    private fun bothSizes(name: String, keyboard: Boolean = false) {
        capture(name, keyboard)
        large = true
        capture("$name-2x", keyboard)
        large = false
        compose.waitForIdle()
    }

    @Test fun stoppingAndStartingKeepReadableHistory() {
        mount()
        compose.waitUntil(5000) { !live.conversations.first().unread }
        fake.holdStopping = true
        compose.runOnIdle { model.change(profile) }
        await("Stopping…")
        text("Stop requested").assertExists()
        text("Send answer").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send").assertDoesNotExist()
        bothSizes("stopping")
        screen = profile
        await("Stopping…")
        text("Pool swap + integration tests").assertExists()
        Assert.assertEquals(1, manager.overview().search("Pool swap").threads.size)
        capture("stopping-profile")
        compose.waitUntil(7500) { model.uiState.value.notices[profile] == null }
        fake.starting("s2")
        await("Starting…")
        tap("Pool swap + integration tests")
        await("Answer once api-refactor is running")
        text("Send answer").assertDoesNotExist()
        bothSizes("starting")
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun blockedCopyKeepsDraftEditable() {
        mount()
        val field = compose.onNode(hasSetTextAction())
        field.performClick().performTextInput("Check logs")
        actions.record(Send(ItemId("desk", "lost"), live.conversations.first().goblin, "Check logs", "c1", instance = "i1"))
        await("◷ An earlier message is still unconfirmed. It wasn’t sent again.")
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        text("Retry").assertDoesNotExist()
        field.assertIsFocused().assertTextContains("Check logs")
        bothSizes("blocked", true)
        field.performTextReplacement("Check the build instead")
        compose.onNodeWithContentDescription("Send").assertIsEnabled()
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun receiptBeforeNotificationKeepsOpeningUntilListed() {
        mount(create)
        fake.holdSendNotification = true
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("An update please")
        text("Send").performClick()
        await("Opening conversation…")
        Assert.assertEquals(create, screen)
        text("Send").assertDoesNotExist()
        bothSizes("opening")
        compose.mainClock.advanceTimeBy(11000)
        await("Sent. Waiting for the Server to list it.")
        bothSizes("opening-slow")
        fake.releaseSendNotification()
        compose.waitUntil(5000) { screen is ThreadPage }
        Assert.assertEquals(profile.thread("c5"), screen)
        Assert.assertEquals(1, fake.sends)
    }

    @Test fun backBeforeReceiptDoesNotRedirectNextVisit() {
        mount(create)
        fake.delayNext = "messages.send"
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("A fresh conversation")
        text("Send").performClick()
        compose.waitUntil(2000) { fake.delayNext == null }
        icon("Back")
        compose.waitForIdle()
        fake.releaseReply()
        await("A fresh conversation")
        tap("New conversation")
        compose.waitForIdle()
        Assert.assertEquals(create, screen)
        text("Send").assertIsNotEnabled()
        Assert.assertEquals(1, fake.sends)
    }

    @Test fun discardAfterNewMessage() {
        mount()
        compose.onNode(hasSetTextAction()).performTextInput("Discard this")
        fake.askAgain()
        await("Yes")
        icon("Send")
        await("Send as written")
        text("Discard").performClick()
        Assert.assertEquals("", model.draft(page).body)
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun rejectedDraftRestoresFromRoom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, ActionDatabase::class.java).build()
        try {
            val first = ConversationViewModel(manager, db.drafts())
            compose.waitUntil(5000) { first.uiState.value.ready && manager.overview().waiting.size == 3 }
            fake.sendError = -32004
            val draft = first.draft(page).copy(body = "Keep me", parent = "m1", seen = "m1")
            compose.runOnUiThread { first.submit(draft, live.conversations.first()) }
            compose.waitUntil(5000) { runBlocking { db.drafts().all().singleOrNull()?.failed == true } }
            val second = ConversationViewModel(manager, db.drafts())
            compose.waitUntil(5000) { second.uiState.value.ready }
            Assert.assertEquals(draft.copy(failed = true), second.draft(page))
            Assert.assertEquals(1, fake.sends)
        } finally {
            db.close()
        }
    }
}
