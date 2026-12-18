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
import io.github.hansffu.goblins.conversation.*
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.raids.RaidPage
import io.github.hansffu.goblins.setup.*
import io.github.hansffu.goblins.sync.ConnectionManager
import io.github.hansffu.goblins.ui.components.Tabs
import io.github.hansffu.goblins.ui.theme.palette
import java.io.File
import kotlinx.coroutines.*
import org.junit.*

class StartWorkStatesTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fake = FakeServer().apply { seedOverview(true) }
    private val entry = ServerEntry("test-desk", "hansf-desktop", "dev")
    private val manager = ConnectionManager(scope, ServerStore { listOf(entry) }, MemoryActions()) { fake.connect() }
    private val route = mutableStateOf<Any>(Projects())
    private var setupModel = SetupViewModel(manager)
    private val chat = ConversationViewModel(manager)
    private val projects = ProjectsViewModel(InstrumentationRegistry.getInstrumentation().targetContext, manager)
    private var scale = "normal"

    @After fun stop() { manager.close(); scope.cancel() }

    private fun mount(double: Boolean, ready: String = "goblins") {
        if (double) scale = "double"
        compose.setContent {
            val live by manager.connections.collectAsState()
            val state = Overview(listOf(entry, ServerEntry("other", "offline", "dev")),
                live + ("other" to Connection.Offline))
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (double) 2f else 1f)) {
                MaterialTheme(colorScheme = palette) {
                    Surface(Modifier.fillMaxSize(), color = palette.background) {
                        Column(Modifier.safeDrawingPadding()) {
                            Box(Modifier.weight(1f)) {
                                val back = { route.value = Projects() }
                                key(route.value) {
                                    when (val p = route.value) {
                                        is Projects -> ProjectScreen(state, back, p, projects, { route.value = it })
                                        is Setup -> SetupScreen(state, back, p, setupModel, chat, { route.value = it }) { route.value = it }
                                        is ThreadPage -> ConversationScreen(state, back, p, chat, { route.value = it })
                                        is Profile -> GoblinScreen(state, back, p, chat, { route.value = it }, { route.value = it }, { route.value = it }, { route.value = it }, {})
                                    }
                                }
                            }
                            if (route.value !is Setup && WindowInsets.ime.getBottom(LocalDensity.current) == 0)
                                Tabs(false, state) {}
                        }
                    }
                }
            }
        }
        await(ready)
    }
    private fun text(label: String) = compose.onNodeWithText(label)
    private fun await(label: String) = compose.waitUntil(8000) {
        compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(label: String) = text(label).performScrollTo().performClick()
    private fun capture(name: String) {
        val captures = InstrumentationRegistry.getArguments().getString("startScreenshots")
        if (captures == "focused") {
            if (name !in setOf("paused", "partial", "unconfirmed", "back", "blocked")) return
        } else if (captures != "true") return
        compose.waitForIdle()
        android.os.SystemClock.sleep(250)
        val runner = InstrumentationRegistry.getInstrumentation()
        val bitmap = runner.uiAutomation.takeScreenshot()
        File(runner.targetContext.cacheDir, "start-$scale-$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test fun newGoblinWithoutHistoryRefreshesChoicesOnReconnect() {
        projects.pin(ItemId(entry.id, "/work/goblins"), false)
        fake.seedEmpty()
        manager.reconnect(entry.id)
        mount(false, "For Hosts without recent projects, enter an absolute path above.")
        compose.onNode(hasSetTextAction()).performTextReplacement("/work/new")
        tap("Use /work/new on ${entry.label}")
        await("bash")
        tap("Configuration")
        await("reviewer")
        tap("codex")
        tap("high")
        fake.configurations = fake.configurations.copy(configuration = "/updated.json")
        manager.reconnect(entry.id)
        await("/updated.json")
        text("Use Configuration").assertIsNotEnabled()
        tap("codex")
        tap("medium")
        tap("No override")
        text("Use Configuration").performClick()
        await("codex")
        text("Run").performClick()
        compose.waitUntil(8000) { route.value is Profile }
        val row = manager.overview().goblins.single()
        Assert.assertEquals(Configuration("codex", "/updated.json", emptyMap()), row.launch)
        Assert.assertNull(row.raid)
    }

    @Test fun inviteRefreshRequiresReselectionAndDropsOldOverrides() {
        route.value = Projects(entry.id, "i1", "r1")
        mount(false)
        tap("goblins")
        await("codex")
        tap("Configuration")
        await("reviewer")
        tap("high")
        text("Use Configuration").performClick()
        await("codex · effort=high")
        fake.configurations = fake.configurations.copy(configuration = "/new.json")
        tap("Configuration")
        await("/new.json")
        text("Use Configuration").assertIsNotEnabled()
        tap("reviewer")
        text("Use Configuration").performClick()
        await("reviewer")
        text("Run").performClick()
        compose.waitUntil(8000) { route.value is Profile }
        val row = manager.overview().goblins.single { it.id.remote == "run1" }
        Assert.assertEquals(Configuration("reviewer", "/new.json", emptyMap()), row.launch)
        Assert.assertEquals("r1", row.raid?.id?.remote)
    }

    @Test fun unsupportedServerStillOffersSeenAndManualConfigurations() {
        fake.configurationError = -32601
        mount(false)
        tap("goblins")
        await("codex · effort=medium")
        tap("Configuration")
        await("Seen on this Host")
        tap("Other Configuration…")
        text("Configuration name").assertExists()
        text("Absolute manifest path").assertExists()
    }

    @Test fun normal() = flow(false)
    @Test fun doubleText() = flow(true)

    @Test fun raidChoices() = raidFlow(false)
    @Test fun raidChoicesDouble() = raidFlow(true)

    private fun raidFlow(double: Boolean) {
        mount(double)
        tap("goblins")
        await("codex")
        text("Raid · None").performScrollTo()
        capture("none")
        compose.onNode(hasSetTextAction()).performScrollTo().performClick().performTextReplacement("Keep this task")
        text("Run").assertIsDisplayed()
        capture("keyboard")

        tap("Raid · None")
        await("No Raid")
        tap("release-2-4")
        text("Use Raid").performClick()
        tap("Role · No role")
        await("qa")
        capture("roles")
        tap("qa")
        text("Use Role").performClick()
        text("Role · qa").performScrollTo()
        capture("chosen")
        fake.omitLaunchRaid = true
        text("Run").performClick()
        await("Partly done")
        text("Open release-2-4").assertExists()
        text("Keep this task").assertExists()
        text("Run").assertDoesNotExist()
        capture("missing")
        Assert.assertEquals(0, fake.sends)
        fake.omitLaunchRaid = false
        compose.runOnIdle {
            setupModel = SetupViewModel(manager)
            route.value = Setup(entry.id, "i1", "/work/goblins", "r1")
        }
        await("release-2-4")
        text("Role · No role").performScrollTo()
        capture("fixed")
        tap("Role · No role")
        tap("qa")
        text("Use Role").performClick()
        text("Run").performClick()
        compose.waitUntil(8000) { route.value is Profile }
        fake.raidCandidates()
        val roster = manager.overview().connected.single().live!!.rosters.first { it.raid.id.remote == "r1" }
        runBlocking { manager.changeRaid(roster, RaidAction.Remove(ItemId(entry.id, "s1"))) }
        compose.waitUntil(8000) { manager.overview().connected.single().live!!.rosters.any { it.raid.paused } }
        compose.runOnIdle {
            setupModel = SetupViewModel(manager)
            route.value = Setup(entry.id, "i1", "/work/goblins")
        }
        await("Raid · None")
        tap("Raid · None")
        await("New Raid…")
        capture("raids")
        tap("New Raid…")
        val field = compose.onNode(hasSetTextAction() and hasText("Raid name"))
        field.performScrollTo().performClick().performTextReplacement("web-revamp")
        text("Use Raid").assertIsNotEnabled()
        field.performTextReplacement("phone-work")
        text("Use Raid").assertIsDisplayed()
        capture("new")
        text("Use Raid").performClick()
        tap("Role · No role")
        tap("+ New role")
        compose.onNode(hasSetTextAction() and hasText("New role")).performScrollTo().performClick().performTextReplacement("builder")
        capture("custom")
        text("Use Role").performClick()
        text("Role · builder").performScrollTo()
        capture("new-summary")
        text("Run").performClick()
        compose.waitUntil(8000) { route.value is Profile }
        Assert.assertEquals(3, fake.starts)
    }

    private fun flow(double: Boolean) {
        mount(double)
        projects.pin(ItemId(entry.id, "/work/goblins"), true)
        await("PINNED")
        capture("projects")
        tap("goblins")
        await("codex")
        capture("setup")
        compose.onAllNodesWithText("Change")[0].performScrollTo().performClick()
        await("Reasoning effort")
        tap("high")
        capture("options")
        text("Use Configuration").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("What changed today?")
        fake.delayNext = "sessions.start"
        text("Run").performClick()
        await("Running…")
        compose.waitUntil(8000) { fake.starts == 1 }
        capture("running")
        fake.releaseReply()
        await("What changed today?")
        capture("conversation")
        compose.runOnIdle { Assert.assertTrue(route.value is ThreadPage) }

        fun setup(raid: String? = null) {
            compose.runOnIdle {
                setupModel = SetupViewModel(manager)
                route.value = Setup(entry.id, "i1", "/work/goblins", raid)
            }
            await("codex")
        }
        setup()
        text("Run").performClick()
        compose.waitUntil(8000) { route.value is Profile }
        await("helper-2")
        capture("details")

        setup("r1")
        compose.onNode(hasSetTextAction()).performTextReplacement("Keep this task")
        text("release-2-4").performScrollTo()
        capture("invite")
        val roster = manager.overview().connected.single().live!!.rosters.single()
        runBlocking { manager.changeRaid(roster, RaidAction.Remove(ItemId(entry.id, "s1"))) }
        await("This Raid is paused. Pick a new owner first.")
        text("Run").assertIsNotEnabled()
        capture("paused")
        text("Open release-2-4").performClick()
        compose.runOnIdle {
            Assert.assertEquals(RaidPage(entry.id, "i1", "r1"), route.value)
            route.value = Setup(entry.id, "i1", "/work/goblins", "r1")
        }
        await("Keep this task")

        setup()
        fake.sendError = -32602
        compose.onNode(hasSetTextAction()).performTextReplacement("Review this")
        text("Run").performClick()
        await("Partly done")
        capture("partial")
        text("Review this").assertExists()
        text("Open helper-3").assertExists()
        fake.sendError = null
        tap("Send message")
        compose.waitUntil(8000) { route.value is ThreadPage }
        Assert.assertEquals(3, fake.starts)
        Assert.assertEquals(3, fake.sends)
        setup()
        compose.onNode(hasSetTextAction()).performTextReplacement("Confirm this")
        fake.dropStartReply = true
        text("Run").performClick()
        await("Unconfirmed")
        text("Run").assertDoesNotExist()
        capture("unconfirmed")
        compose.onNodeWithContentDescription("Back").performClick()
        await("goblins")
        capture("back")
        compose.runOnIdle { setupModel = SetupViewModel(manager) }
        tap("goblins")
        await("codex")
        compose.onNode(hasSetTextAction()).performTextReplacement("Confirm this")
        await("Waiting to confirm the last Run.")
        text("Run").assertIsNotEnabled()
        capture("blocked")
        Assert.assertEquals(4, fake.starts)
    }
}
