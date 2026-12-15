package io.github.hansffu.goblins

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.raids.*
import io.github.hansffu.goblins.sync.ConnectionManager
import io.github.hansffu.goblins.ui.components.Tabs
import io.github.hansffu.goblins.ui.theme.palette
import java.io.File
import kotlinx.coroutines.*
import org.junit.*

class RaidStatesTest {
    @get:Rule val compose = createComposeRule()
    private val entry = ServerEntry("desk", "hansf-desktop", "dev")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fake = FakeServer { System.currentTimeMillis().toULong() }.apply {
        seedOverview(true)
        raidCandidates()
    }
    private val manager = ConnectionManager(scope, ServerStore { listOf(entry) }, MemoryActions()) { fake.connect() }
    private val model = RaidViewModel(manager)
    private val page = RaidPage("desk", "i1", "r1")
    private val route = mutableStateOf<Any>(page)
    private var scale = "normal"

    @After fun stop() { manager.close(); scope.cancel() }

    private fun mount(double: Boolean) {
        if (double) scale = "double"
        compose.setContent {
            val live by manager.connections.collectAsState()
            val state = Overview(listOf(entry), live)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (double) 2f else 1f)) {
                MaterialTheme(colorScheme = palette) {
                    Surface(Modifier.fillMaxSize(), color = palette.background) {
                        Column(Modifier.safeDrawingPadding()) {
                            Box(Modifier.weight(1f)) {
                                val back = { route.value = page }
                                key(route.value) {
                                    when (val p = route.value) {
                                        is RaidPage -> RaidScreen(state, back, p, model, { route.value = it }, { route.value = it }, { route.value = it })
                                        is Member -> MemberSheet(state, back, p, model, { route.value = it }, { route.value = it }, { route.value = it })
                                        is Invite -> InviteScreen(state, back, p, model, { route.value = it })
                                        is ActivityPage -> RaidActivity(state, back, p, model, { route.value = it })
                                    }
                                }
                            }
                            Tabs(false, state) {}
                        }
                    }
                }
            }
        }
        await("Invited")
    }

    private fun text(label: String) = compose.onNodeWithText(label)
    private fun await(label: String) = compose.waitUntil(8000) {
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(label: String) = text(label).performScrollTo().performClick()
    private fun show(next: Any) = compose.runOnIdle { route.value = next; model.uiState.value.feedback.keys.forEach(model::dismiss) }
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("raidScreenshots") != "true") return
        compose.waitForIdle()
        android.os.SystemClock.sleep(250)
        val runner = InstrumentationRegistry.getInstrumentation()
        val bitmap = runner.uiAutomation.takeScreenshot()
        File(runner.targetContext.cacheDir, "raid-$scale-$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test fun normalMembers() = members(false)
    @Test fun doubleMembers() = members(true)
    private fun members(double: Boolean) {
        mount(double)
        capture("members")
        text("Created by lead").assertExists()
        tap("docs-writer")
        await("Message")
        capture("sheet")
        text("Remove from Raid").performScrollTo()
        capture("sheet-actions")
        tap("Make owner")
        await("Make docs-writer Raid owner?")
        capture("transfer")
        compose.onAllNodesWithText("Make owner").onLast().performClick()
        await("docs-writer is now Raid owner.")
        show(page)
        await("Invited")
        text("docs-writer").performScrollTo()
        capture("worked")
        tap("docs-writer")
        await("Message")
        capture("owner")
        tap("Remove from Raid")
        await("Remove")
        capture("remove")
        text("Cancel").performClick()
        show(Member("desk", "i1", "r1", "s1"))
        tap("Make owner")
        capture("transfer-back")
        text("Cancel").performClick()
        show(page)
        fake.trimHistory(2)
        compose.waitUntil(8000) { manager.overview().hosts.single().live?.history?.incomplete == true }
        text("Invited").assertDoesNotExist()
        text("docs-writer").performScrollTo()
        capture("missing-origin")
        tap("Dissolve")
        await("Leave them running")
        capture("dissolve")
        text("Stop them too").performScrollTo()
        capture("dissolve-choices")
        tap("Stop them too")
        fake.changeDesktopForRaid()
        await("test-runner · …s3 already left the Raid. Nothing was sent.")
        text("test-runner · …s3 already left the Raid. Nothing was sent.").performScrollTo()
        capture("stale")
        text("Dissolve and stop 4").assertIsNotEnabled()
        val before = fake.raidWrites
        tap("Review changes")
        text("test-runner · …s9 (new Member)").assertExists()
        text("Leave them running").assertIsSelected()
        compose.onAllNodesWithText("Dissolve").onLast().assertIsEnabled()
        Assert.assertEquals(before, fake.raidWrites)
        capture("reviewed")
        text("Cancel").performClick()
        tap("test-runner")
        tap("Remove from Raid")
        await("Remove")
        val roster = manager.overview().roster(page)!!
        runBlocking { manager.changeRaid(roster, RaidAction.Remove(ItemId("desk", "s9"))) }
        await("Close")
        text("Remove").assertDoesNotExist()
        text("Review changes").assertDoesNotExist()
        capture("vanished")
    }

    @Test fun normalInvite() = invite(false)
    @Test fun doubleInvite() = invite(true)
    private fun invite(double: Boolean) {
        mount(double)
        tap("Invite to Raid")
        await("shell")
        text("In Raid web-revamp").assertHasNoClickAction()
        capture("invite")
        text("release-integration-verification").performScrollTo()
        capture("invite-list")
        tap("shell")
        tap("qa")
        tap("release-integration-verification")
        text("Invite 2 Goblins").performScrollTo()
        capture("multi")
        tap("Invite 2 Goblins")
        compose.waitUntil(8000) { manager.overview().roster(page)?.members?.size == 6 && model.uiState.value.busy.isEmpty() }
        text("Dismiss").performScrollTo()
        capture("added")
        show(page)
        tap("release-integration-verification")
        tap("Make owner")
        compose.onAllNodesWithText("Make owner").onLast().performClick()
        await("release-integration-verification is now Raid owner.")
        show(page)
        text("release-integration-verification").performScrollTo()
        capture("long-owner")
    }

    @Test fun normalPaused() = paused(false)
    @Test fun doublePaused() = paused(true)
    private fun paused(double: Boolean) {
        mount(double)
        tap("lead")
        tap("Remove from Raid")
        text("Remove").performClick()
        await("Removed lead. Raid paused.")
        show(page)
        await("Pick a new owner")
        capture("paused")
        tap("Pick a new owner")
        await("Make owner")
        capture("pick")
        text("Cancel").performClick()
        tap("Stop Members")
        await("Select all")
        compose.onAllNodesWithText("Stop Members").onLast().assertIsNotEnabled()
        capture("stop")
        tap("Select all")
        text("Stop 3 Members").assertIsEnabled()
        text("Cancel").performClick()
        tap("Pick a new owner")
        compose.onAllNodesWithText("api-refactor").onLast().performClick()
        text("Make owner").performClick()
        await("api-refactor is now Raid owner.")
    }

    @Test fun normalActivity() = activity(false)
    @Test fun doubleActivity() = activity(true)
    private fun activity(double: Boolean) {
        mount(double)
        text("Latest between Members").performScrollTo()
        text("See all in Activity").performScrollTo()
        capture("latest")
        tap("api-refactor")
        tap("View messages with Members")
        await("Tests are running. I’ll send the results here.")
        capture("filtered")
        show(page)
        fake.trimHistory(2)
        fake.changeDesktopForRaid()
        compose.waitUntil(8000) { manager.overview().hosts.single().live?.history?.incomplete == true }
        tap("Activity")
        await("Tests are running. I’ll send the results here.")
        capture("activity")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        text("ⓘ  Earlier messages may be missing from Activity.").assertExists()
        capture("retention")
        text("All Members ▾").performClick()
        await("Not Members now")
        capture("filter")
        text("test-runner · …s3 · not a Member now").performClick()
        await("Tests are running. I’ll send the results here.")
        capture("departed")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        capture("departed-filter")
    }
}
