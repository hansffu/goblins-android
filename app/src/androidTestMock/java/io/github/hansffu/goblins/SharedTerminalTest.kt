package io.github.hansffu.goblins

import android.content.pm.ActivityInfo
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SharedTerminalTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun text(label: String) = compose.onNodeWithText(label)
    private fun waitFor(label: String, step: String = label) {
        compose.waitUntil(step, 10_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }
    private fun back() = compose.onNodeWithContentDescription("Back").performClick()
    private fun more() = compose.onNodeWithContentDescription("More").performClick()

    @Test fun listTakeoverDetachConfirmCloseAndCreateShell() {
        waitFor("api-refactor")
        val server = (compose.activity.application as GoblinsApplication).store.backend.hosts.getValue("hansf-desktop")
        val agent = server.addShared("s2", "tests", agent = true, preview = "running\nall passed\n", attached = true)
        val first = server.addShared("s2")
        val second = server.addShared("s2")
        val detaches = server.sharedDetaches
        val creates = server.sharedCreates
        var created: String? = null
        try {
            text("api-refactor").performScrollTo().performClick()
            waitFor("TERMINALS · 3")
            waitFor("all passed")
            text("BY API-REFACTOR").assertExists()
            compose.onAllNodesWithText("BY YOU").assertCountEquals(2)
            compose.onAllNodesWithText("shell").assertCountEquals(2)
            text(second.id).assertExists()
            text(first.id).performScrollTo().performClick()
            waitFor("Live")
            text("api-refactor · ${first.id} · by you").assertExists()
            server.setRecent("s2", first.id, "new output")
            back()
            waitFor("new output")
            compose.waitUntil(5000) { server.shared("s2").none { it.id == first.id && it.attached } }
            waitFor("OPEN ELSEWHERE")
            text(agent.id).performScrollTo().performClick()
            text("Cancel").performClick()
            assertEquals(detaches, server.sharedDetaches)
            assertTrue(server.shared("s2").single { it.id == agent.id }.attached)
            text(agent.id).performScrollTo().performClick()
            text("Detach and open").performClick()
            waitFor("Live")
            assertEquals(detaches + 1, server.sharedDetaches)
            more()
            text("Close terminal…").performClick()
            compose.onNodeWithText("api-refactor started this terminal", substring = true).assertExists()
            compose.onNodeWithText("tests (${agent.id})", substring = true).assertExists()
            text("Cancel").performClick()
            text("Live").assertExists()
            more()
            text("Close terminal…").performClick()
            text("Close terminal").performClick()
            waitFor("tests ended")
            text("Back").performClick()
            waitFor("TERMINALS · 2")
            text(agent.id).assertDoesNotExist()
            text("+ New").performScrollTo().performClick()
            compose.onNodeWithText("don't type passwords here", substring = true).assertExists()
            compose.onNode(hasSetTextAction()).performTextInput("t1")
            text("Create").assertIsNotEnabled()
            compose.onNode(hasSetTextAction()).performTextClearance()
            text("Create").performClick()
            compose.waitUntil("Create accepted once", 5000) { server.sharedCreates == creates + 1 }
            val shell = server.shared("s2").single { it.id != first.id && it.id != second.id }
            created = shell.id
            assertNull(shell.name)
            waitFor("api-refactor · ${shell.id} · by you")
            waitFor("Live", "New shell attached")
            assertEquals(creates + 1, server.sharedCreates)
            assertEquals(shell.id, server.shared("s2").single { it.attached }.id)
            more()
            text("Detach").performClick()
            waitFor("TERMINALS · 3")
            text("Terminal").performScrollTo().performClick()
            waitFor("Live", "Main attached after Detach")
            more()
            text("Close terminal…").assertDoesNotExist()
            text("Detach").performClick()
            waitFor("TERMINALS · 3")
            assertEquals(setOf(first.id, second.id, shell.id), server.shared("s2").map { it.id }.toSet())
        } finally {
            created?.let { server.endShared("s2", it) }
            listOf(first, second, agent).forEach { server.endShared("s2", it.id) }
        }
    }

    private fun View.grid(): TerminalGrid? {
        if (this is TerminalGrid) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).grid()?.let { return it }
        return null
    }

    @Test fun exitFreezesGridThroughKeyboardDismissalAndRotation() {
        waitFor("api-refactor")
        val server = (compose.activity.application as GoblinsApplication).store.backend.hosts.getValue("hansf-desktop")
        val shell = server.addShared("s2", "logs")
        text("api-refactor").performScrollTo().performClick()
        waitFor(shell.id)
        text(shell.id).performScrollTo().performClick()
        waitFor("Live")
        text("Keyboard").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Keyboard").fetchSemanticsNodes().isEmpty() }
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        fun grid() = checkNotNull(compose.activity.window.decorView.grid())
        fun size() = checkNotNull(grid().frame).let { it.cols to it.rows }
        val before = compose.runOnIdle { size() }
        val count = server.resizeRequests
        compose.runOnIdle {
            for (code in listOf(KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_I,
                    KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_ENTER)) {
                grid().onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code))
            }
        }
        waitFor("Ended")
        text("Its program exited.").assertExists()
        text("Keyboard").assertDoesNotExist()
        text("Paste").assertDoesNotExist()
        fun frozen() {
            compose.mainClock.advanceTimeBy(800)
            compose.runOnIdle {
                assertEquals(before, size())
                assertEquals(count, server.resizeRequests)
            }
        }
        frozen()
        for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)) {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = orientation }
            compose.waitUntil(8000) {
                val view = compose.activity.window.decorView
                (view.width > view.height) == (orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
            }
            waitFor("logs ended")
            frozen()
        }
        text("Back").performClick()
        waitFor("+ New")
        text(shell.id).assertDoesNotExist()
    }
}
