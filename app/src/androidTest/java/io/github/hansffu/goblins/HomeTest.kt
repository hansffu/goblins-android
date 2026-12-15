package io.github.hansffu.goblins

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import io.github.hansffu.goblins.conversation.Profile
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.home.HomeLinks
import io.github.hansffu.goblins.home.HomeScreen
import io.github.hansffu.goblins.hosts.AddHost
import io.github.hansffu.goblins.hosts.Hosts
import io.github.hansffu.goblins.raids.RaidPage
import io.github.hansffu.goblins.setup.Projects
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HomeTest {
    @get:Rule val compose = createComposeRule()
    private val host = ServerEntry("a", "desk", "dev")
    private val offline = ServerEntry("b", "hidden", "dev")
    private fun id(value: String) = ItemId("a", value)
    private val goblin = Goblin(id("s1"), "lead", "agent", Activity.WORKING, id("/repo"),
        Raid(id("r"), "release", true), "qa\n\u202eRole", false)
    private val live = Connection.Live("i", listOf(goblin), listOf(HostRequest(id("p"), goblin.id,
        "pending", RequestKind.PACKAGE)), listOf(
        Conversation(id("t"), goblin.id, "blocking", listOf(Message(id("m"), "", false)), "", true),
        Conversation(id("u"), goblin.id, "open", emptyList(), "", true)), MailboxFreshness.CURRENT)
    private fun state(connection: Connection) =
        Overview(listOf(host, offline), mapOf("a" to connection, "b" to Connection.Offline))
    private val screen = mutableStateOf(state(live))
    private var target: Any? = null
    private fun show() = compose.setContent {
        HomeScreen(screen.value, HomeLinks({ target = it })) {}
    }
    private fun text(value: String) = compose.onNodeWithText(value)

    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test fun projectHeadingsAndMissingRoleAtDoubleFontScale() {
        fun member(name: String, path: String?) = goblin.copy(id = id(name), agentName = name,
            project = path?.let(::id), hasCheckout = path != null, role = null)
        val rows = listOf(member("first", "/a/app"), member("second", "/b/app"),
            member("writer", "/a/docs"), member("other", null))
        screen.value = state(live.copy(goblins = rows, requests = emptyList(), conversations = emptyList()))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                HomeScreen(screen.value, HomeLinks({ target = it })) {}
            }
        }
        text("release").assert(heading).assertHasClickAction()
        for (path in listOf("/a/app", "/b/app")) {
            text(path).performScrollTo().assertIsDisplayed().assert(heading)
                .assertContentDescriptionEquals("Project $path")
        }
        text("APP").assertDoesNotExist()
        text("DOCS").performScrollTo().assertIsDisplayed().assert(heading)
            .assertContentDescriptionEquals("Project docs")
        text("/a/docs").assertDoesNotExist()
        text("Project unavailable").performScrollTo().assertIsDisplayed().assert(heading)
        text("other").performScrollTo().assertIsDisplayed().assert(hasText("No role"))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
        text("agent").assertDoesNotExist()
    }

    @Test fun separateMarkersAndPausedRaid() {
        show()
        compose.onNode(hasText("lead") and hasText("qa  Role") and hasText("working") and
            hasText("Unread") and hasText("Question") and hasText("Host request"))
            .assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(56f))
        compose.onNode(hasText("Paused") and hasText("Manage") and hasText("desk") and hasText("· 1 member")).performClick()
        assertEquals(RaidPage("a", "i", "r"), target)
        text("hidden").assertDoesNotExist()
    }

    @Test fun touchHoldsOriginalRowAndTargetUntilRelease() {
        show()
        text("lead").performTouchInput { down(center) }
        compose.runOnIdle {
            screen.value = state(live.copy(instance = "next", goblins = listOf(
                goblin.copy(id = id("s2"), agentName = "replacement", raid = null, activity = null))))
        }
        text("lead").assertIsDisplayed()
        text("replacement").assertDoesNotExist()
        compose.onRoot().performTouchInput { up() }
        text("replacement").assertIsDisplayed()
        assertEquals(Profile("a", "i", "s1"), target)
        text("working").assertDoesNotExist()
        text("unknown").assertDoesNotExist()
        text("Not in a Raid").assert(heading)
        text("/repo").assertIsDisplayed().assert(heading).assert(hasText("desk"))
            .assertContentDescriptionEquals("desk, /repo")
        text("agent").assertIsDisplayed()
    }

    @Test fun coverageAndActions() {
        screen.value = Overview(emptyList(), emptyMap())
        show()
        text("Add Host").performClick()
        assertEquals(AddHost, target)
        screen.value = state(Connection.Connecting())
        text("Connecting to your Hosts…").assertIsDisplayed()
        screen.value = state(Connection.Offline)
        text("No Servers connected").assertIsDisplayed()
        text("See why on Hosts").performClick()
        assertEquals(Hosts, target)
        screen.value = state(live.copy(goblins = emptyList()))
        text("No Goblins running on desk").assertIsDisplayed()
        text("No Servers connected").assertDoesNotExist()
        text("Start work").performClick()
        assertEquals(Projects(), target)
    }
}
