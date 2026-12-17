package io.github.hansffu.goblins

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.conversation.ConversationViewModel
import io.github.hansffu.goblins.conversation.NewConversation
import io.github.hansffu.goblins.conversation.NewThread
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.inbox.*
import io.github.hansffu.goblins.navigation.Root
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.sync.ConnectionManager
import io.github.hansffu.goblins.ui.components.Tabs
import io.github.hansffu.goblins.ui.theme.palette
import java.io.File
import kotlinx.coroutines.*
import org.junit.*

class RequestStatesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val entry = ServerEntry("lab", "hetzner-1", "dev")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fake = FakeServer { System.currentTimeMillis().toULong() }
    private lateinit var manager: ConnectionManager
    private lateinit var chat: ConversationViewModel
    private var screen by mutableStateOf<Any>(Root)
    private var large by mutableStateOf(false)
    private val hold = "Hold to approve once"
    private val command = "systemctl --user restart web"
    private val long = "printf " + "abcdefghij".repeat(12) + "END"
    private val hostile = "$long\n\t# check\u200B\u0430\u001B  "

    @After fun stop() { manager.close(); scope.cancel() }

    private fun review(id: String) = Review("lab", "i1", "s2", id, if (id == "p2") "approval-2" else "approval-$id")

    private fun mount(initial: Any = review("p2"), raw: String = command, directory: String = "/work/web",
                      other: FakeServer? = null) {
        fake.seedRequests(raw, directory)
        val entries = if (other == null) listOf(entry) else listOf(entry, ServerEntry("desk", "desktop", "dev"))
        manager = ConnectionManager(scope, ServerStore { entries }, MemoryActions()) {
            if (it == entry) fake.connect() else checkNotNull(other).connect()
        }
        val model = InboxViewModel(manager)
        chat = ConversationViewModel(manager)
        screen = initial
        compose.waitUntil(8000) { manager.overview().waiting.size == 6 * entries.size }
        compose.setContent {
            val states by manager.connections.collectAsState()
            val state = Overview(entries, states)
            val back = { screen = Root }
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides if (large) Density(density.density, 2f) else density) {
                MaterialTheme(colorScheme = palette) {
                    Surface(Modifier.fillMaxSize(), color = palette.background) {
                        Column(Modifier.safeDrawingPadding()) {
                            Box(Modifier.weight(1f)) {
                                key(screen) {
                                    when (val route = screen) {
                                        is Review -> RequestScreen(state, back, route, model, { screen = it })
                                        is NewThread -> NewConversation(state, back, route, chat) { screen = it }
                                        else -> InboxScreen(state, model, InboxLinks({ screen = it }))
                                    }
                                }
                            }
                            if (screen !is Review) Tabs(true, state) {}
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun text(label: String) = compose.onNodeWithText(label)
    private fun tap(label: String) = text(label).performClick()
    private fun await(label: String) = compose.waitUntil(8000) {
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("requestScreenshots") != "true") return
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "request-$name-${if (large) 2 else 1}.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
    private fun both(name: String) {
        capture(name)
        large = true
        compose.waitForIdle()
        capture(name)
        large = false
        compose.waitForIdle()
    }
    private fun dialog() {
        val actions = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { actions.single { it.label == "Approve once" }.action() }
        await("Run once")
    }

    private fun refreshActivity() {
        fake.refreshActivity("s2")
        compose.waitUntil(5000) { manager.overview().goblins.single { it.id.remote == "s2" }.activity == Activity.WORKING }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("This request changed", substring = true).assertDoesNotExist()
    }

    @Test fun incidentalRefreshDuringHold() {
        mount()
        compose.mainClock.autoAdvance = false
        text(hold).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(650)
        refreshActivity()
        text("Keep holding…").assertIsDisplayed()
        capture("refreshed-hold")
        compose.mainClock.advanceTimeBy(900)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        await("✓ Approved")
        Assert.assertEquals(1, fake.decisions)
    }

    @Test fun incidentalRefreshDuringConfirmation() {
        mount()
        dialog()
        refreshActivity()
        tap("Run once")
        await("✓ Approved")
        Assert.assertEquals(1, fake.decisions)
    }

    @Test fun reconnectRestoresReviewWithoutResending() {
        mount()
        fake.decisionError = -32603
        tap("Deny")
        await("The request still shows as waiting.")
        fake.delayNext = "state.subscribe"
        manager.reconnect(entry.id)
        await("Reconnecting…")
        text("◷ Decision not confirmed yet").assertExists()
        both("reconnecting")
        compose.waitUntil(5000) { fake.delayNext == null }
        fake.releaseReply()
        await("The request still shows as waiting.")
        text(hold).assertDoesNotExist()
        Assert.assertEquals(1, fake.decisions)
    }

    @Test fun directorySpaces() {
        mount(directory = " /work/my  project ")
        for (size in listOf(false, true)) {
            large = size
            compose.onNodeWithContentDescription("2 spaces", substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("⟦·⟧/work/my⟦·⟧⟦·⟧project⟦·⟧", useUnmergedTree = true).assertExists()
            capture("directory")
        }
    }

    @Test fun notificationGuards() {
        mount(review("p2").copy(approval = null))
        text("Open this request from Inbox to check its details.").assertExists()
        text(hold).assertDoesNotExist()
        both("no-identity")
        screen = review("p2").copy(instance = "old")
        await("The Server on hetzner-1 restarted. Open this request again from Inbox.")
        both("restarted")
        Assert.assertEquals(0, fake.decisions)
    }

    @Test fun holdAndProgress() {
        mount()
        both("command")
        for (size in listOf(false, true)) {
            large = size
            compose.onNodeWithText("won’t be told why", substring = true).performScrollTo().assertIsDisplayed()
            capture("scrolled")
        }
        large = false
        text(hold).performTouchInput { click() }
        await("Hold for 1.5 s to approve")
        both("hint")
        Assert.assertEquals(0, fake.decisions)
        compose.mainClock.autoAdvance = false
        large = true
        compose.mainClock.advanceTimeBy(100)
        text(hold).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(750)
        capture("holding")
        compose.onRoot().performTouchInput { up() }
        large = false
        compose.mainClock.advanceTimeBy(200)
        Assert.assertEquals(0, fake.decisions)
        fake.delayNext = "permissions.decide"
        text(hold).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(750)
        capture("holding")
        compose.mainClock.advanceTimeBy(950)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        await("Sending approval…")
        both("deciding")
        compose.waitUntil(5000) { fake.delayNext == null }
        fake.releaseReply()
        await("✓ Approved")
        both("approved")
        fake.changeRequest("p2", "running", true)
        await("Running…")
        both("running")
        fake.changeRequest("p2", "finished", true, exit = 0)
        await("Finished · exit 0")
        both("finished")
        Assert.assertEquals(1, fake.decisions)
    }

    @Test fun exactText() {
        mount(raw = hostile)
        compose.onNodeWithContentDescription("zero-width space, U+200B", substring = true).assertExists()
        for (size in listOf(false, true)) {
            large = size
            compose.onNodeWithText(long, useUnmergedTree = true).performScrollTo()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(long, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            Assert.assertFalse(layout.hasVisualOverflow)
            Assert.assertEquals(long.length, layout.getLineEnd(layout.lineCount - 1))
            capture("long")
            compose.onNodeWithText("U+200B", substring = true, useUnmergedTree = true).performScrollTo()
            capture("hidden")
        }
    }

    @Test fun accessibleAndFailure() {
        mount()
        dialog()
        tap("Run once")
        await("✓ Approved")
        fake.changeRequest("p2", "failed", true, exit = 2)
        await("⚠ Failed · exit 2")
        both("failed")
        Assert.assertEquals(1, fake.decisions)
    }

    @Test fun staleConfirmation() {
        mount()
        dialog()
        fake.changeRequest("p2", replace = true)
        await("A new request replaced this one. Review it in Inbox.")
        text("Run once").assertDoesNotExist()
        Assert.assertEquals(0, fake.decisions)
    }

    @Test fun changedHold() {
        mount()
        compose.mainClock.autoAdvance = false
        text(hold).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(300)
        fake.changeRequest("p2", replace = true)
        compose.waitUntil(5000) { manager.overview().waiting.any { it.request?.reason == "Updated request." } }
        compose.mainClock.advanceTimeBy(1700)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        await("A new request replaced this one. Review it in Inbox.")
        text("Hold cancelled. Nothing was sent.").assertExists()
        both("changed")
        tap("Back to Inbox")
        await("Requests 5")
        Assert.assertEquals(0, fake.decisions)
    }

    @Test fun changedReasonCancelsHold() {
        mount()
        compose.mainClock.autoAdvance = false
        text(hold).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(300)
        fake.changeRequest("p2", reason = "New context.")
        compose.waitUntil(5000) { manager.overview().waiting.any { it.request?.reason == "New context." } }
        compose.mainClock.advanceTimeBy(1700)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        await("ⓘ This request changed. Check it again before deciding. Hold cancelled. Nothing was sent.")
        both("updated")
        Assert.assertEquals(0, fake.decisions)
    }

    @Test fun missingAfterDispatchRemainsUnconfirmed() {
        mount()
        fake.decisionError = -32603
        tap("Deny")
        await("The request still shows as waiting.")
        fake.changeRequest("p2", remove = true)
        await("◷ Decision not confirmed yet")
        compose.onNodeWithText("Nothing was sent", substring = true).assertDoesNotExist()
        both("missing")
        tap("Back to Inbox")
        await("Requests 4")
        Assert.assertEquals(1, fake.decisions)
    }

    @Test fun inactiveGoblin() {
        mount()
        fake.starting("s2")
        await("Goblin stopped or unavailable. This request can no longer be reviewed.")
        both("inactive")
        tap("Back to Inbox")
        await("Requests 0")
        Assert.assertEquals(0, fake.decisions)
    }

    @Test fun packageFailure() {
        mount(review("package"))
        tap("Approve")
        await("✓ Approved")
        fake.changeRequest("package", "failed", true)
        await("⚠ Failed")
        both("package-failure")
    }

    @Test fun staleHold() {
        mount()
        compose.mainClock.autoAdvance = false
        text(hold).performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(250)
        fake.changeRequest("p2", "decided", false)
        compose.waitUntil(5000) { manager.overview().done.isNotEmpty() }
        compose.mainClock.advanceTimeBy(100)
        compose.mainClock.autoAdvance = true
        await("ⓘ Already decided · Denied")
        compose.mainClock.advanceTimeBy(1600)
        compose.onRoot().performTouchInput { up() }
        both("stale")
        Assert.assertEquals(0, fake.decisions)
    }

    @Test fun unknownAndEnded() {
        mount()
        fake.decisionError = -32603
        tap("Deny")
        await("The request still shows as waiting.")
        both("unconfirmed")
        text(hold).assertDoesNotExist()
        fake.changeRequest("p2", "withdrawn")
        await("Withdrawn. The request ended without a decision.")
        both("withdrawn")
        Assert.assertEquals(1, fake.decisions)
    }

    @Test fun denyAndExplain() {
        mount()
        tap("Deny")
        await("Tell frontend why ›")
        both("denied")
        tap("Tell frontend why ›")
        await("Denied: Host command")
        both("explain")
        text(command).assertDoesNotExist()
        text("Send").assertIsNotEnabled()
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun preserveDraft() {
        mount()
        compose.runOnIdle { chat.edit(Draft("lab", "i1", "s2", "", "existing", "Saved subject")) }
        tap("Deny")
        await("Tell frontend why ›")
        tap("Tell frontend why ›")
        await("Saved subject")
        text("existing").assertExists()
        Assert.assertEquals(0, fake.sends)
    }

    @Test fun portDecisionTargetsOnlyTheSelectedHost() {
        val other = FakeServer { System.currentTimeMillis().toULong() }.apply { seedRequests() }
        mount(Root, other = other)
        text("Requests 10").performScrollTo().performClick()
        for (host in listOf("desktop", "hetzner-1")) {
            compose.onAllNodesWithText("web-revamp › web · $host").assertCountEquals(5)
        }
        val approve = "Approve Port forward 127.0.0.1:5173 → :5173 for frontend on desktop"
        compose.onNodeWithContentDescription(approve).performScrollTo().performClick()
        await("Requests 9")
        Assert.assertEquals(1, other.decisions)
        Assert.assertEquals(0, fake.decisions)
        Assert.assertEquals(Root, screen)
        Assert.assertEquals("lab", manager.overview().waiting.single { it.id.remote == "port" }.id.entry)
    }

    @Test fun tappingPackageOpensReviewWithoutDeciding() {
        mount(Root)
        text("pandoc").performScrollTo().performClick()
        await("Approve")
        Assert.assertEquals(review("package"), screen)
        Assert.assertEquals(0, fake.decisions)
        fake.changeRequest("package", replace = true)
        await("A new request replaced this one. Review it in Inbox.")
        text("Approve").assertDoesNotExist()
        Assert.assertEquals(0, fake.decisions)
    }

    @Test fun cardsAndReviews() {
        mount(Root)
        text("Requests 5").performScrollTo().performClick()
        both("cards")
        for (label in listOf("Port forward", "Docker access", "Dev shell refresh")) {
            text(label).performScrollTo()
            both("card-" + label.substringBefore(' '))
        }
        for (id in listOf("package", "port", "docker", "shell")) {
            screen = review(id)
            compose.waitForIdle()
            both(id)
            tap("Approve")
            await("✓ Approved")
            both("$id-approved")
        }
        screen = Root
        await("History")
        compose.onNodeWithText("History").performScrollTo().performClick()
        both("done")
        compose.onAllNodesWithText("✓ Approved").onFirst().performClick()
        text("Approve").assertDoesNotExist()
        text("Deny").assertDoesNotExist()
    }
}
