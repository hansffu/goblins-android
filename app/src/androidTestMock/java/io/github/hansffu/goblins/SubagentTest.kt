package io.github.hansffu.goblins

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.chat.*
import io.github.hansffu.goblins.conversation.TerminalPage
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.*
import kotlinx.coroutines.*
import org.junit.*

class SubagentTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun waitForText(text: String) = compose.waitUntil(5000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun openApproveStopAndRevisitSubagentWithoutLosingTheDraft() {
        val server = FakeServer().apply { seedOverview(true, chat = true) }
        val store = ServerStore { listOf(ServerEntry("desk", "desk", "dev")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = ConnectionManager(scope, store, MemoryActions()) { MockTransport(server) }
        try {
            compose.waitUntil(5000) { manager.connections.value["desk"] is Connection.Live }
            val live = manager.connections.value["desk"] as Connection.Live
            val session = ChatSession(manager, TerminalPage("desk", live.instance, "s4", live.connectionId, false, acp = true), false)
            fun command(text: String) {
                compose.runOnIdle { session.edit(text); session.viewer!!.submit() }
                compose.waitUntil(5000) { session.screen.enabled && session.input.isEmpty() }
            }
            try {
                compose.setContent { ChatScreen("docs-writer", "desk", session) }
                compose.runOnIdle { session.foreground(true) }
                compose.waitUntil(5000) { session.screen.enabled }
                command("/subagents")
                compose.runOnIdle { session.edit("keep me") }

                // Inline, in the same line as the parent's tools.
                compose.onNodeWithText("now: 2 subagents", substring = true).performClick()
                compose.onNodeWithText("Check tests").performClick()
                waitForText("All 48 tests pass.")
                compose.onNodeWithText("Check tests → Parent").assertExists()

                // The bar opens full screen. Only the cancellable subagent offers Stop.
                compose.onNodeWithText("▸ Running · 2 subagents").performClick()
                compose.onAllNodesWithText("Research bb8").onLast().performClick()
                waitForText("Compare bb8")
                compose.onNodeWithText("■ Stop").assertDoesNotExist()
                compose.onNodeWithContentDescription("Back to docs-writer").performClick()
                compose.onAllNodesWithText("Review pool code").onLast().performClick()
                waitForText("load test opens 16")

                compose.runOnIdle { session.edit("") }
                command("/subagent-permission")
                compose.runOnIdle { session.edit("keep me") }
                compose.onNodeWithText("Permission · Review pool code").assertIsDisplayed()
                compose.waitUntil(5000) { "c-tests" in session.screen.details }
                compose.onNodeWithText("Show 2 options ▾").performScrollTo().performClick()
                compose.onNodeWithText("Allow once").performScrollTo().performClick()
                compose.waitUntil(5000) { session.screen.agent!!.pending.isEmpty() }
                compose.onNodeWithText("Permission · Review pool code").assertDoesNotExist()

                compose.onNodeWithText("■ Stop").performClick()
                compose.onNodeWithText("Stop Review pool code?").assertIsDisplayed()
                compose.onNodeWithText("Stop").performClick()
                waitForText("stopping…")
                compose.onNodeWithText("■ Stop").assertDoesNotExist()
                compose.onNodeWithContentDescription("Back to docs-writer").performClick()
                compose.onNodeWithText("keep me").assertExists()

                // A child can finish while it is open. It stays readable, and the bar goes away.
                compose.runOnIdle { session.open("review") }
                compose.runOnIdle { session.edit("") }
                command("/subagents-done")
                waitForText("stopped · 2:31")
                compose.onNodeWithContentDescription("Back to docs-writer").performClick()
                compose.onNodeWithText("Running ·", substring = true).assertDoesNotExist()
            } finally {
                compose.runOnIdle { session.viewModelScope.cancel() }
            }
        } finally {
            manager.close()
            scope.cancel()
        }
    }
}
