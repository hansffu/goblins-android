package io.github.hansffu.goblins

import android.content.pm.ActivityInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TerminalRotationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun rotatingResizesOncePerTurnWithoutReattaching() {
        val app = compose.activity.application as GoblinsApplication
        val goblin = compose.onNodeWithText("api-refactor")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("api-refactor").fetchSemanticsNodes().isNotEmpty() }
        val server = app.store.backend.hosts.getValue("hansf-desktop")
        val attachments = server.terminalAttachments
        goblin.performScrollTo().performClick()
        compose.onNodeWithText("Terminal").performScrollTo().performClick()
        compose.waitUntil(5000) { compose.onNodeWithText("Live").isDisplayed() }
        compose.mainClock.advanceTimeBy(600)
        val initial = server.resizeRequests

        fun turn(orientation: Int, expected: Int, action: String) {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = orientation }
            compose.waitUntil(8000) { server.resizeRequests >= initial + expected }
            compose.onNodeWithContentDescription(action).assertIsDisplayed()
            compose.mainClock.advanceTimeBy(600)
            assertEquals(initial + expected, server.resizeRequests)
            assertEquals(attachments + 1, server.terminalAttachments)
        }

        turn(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, 1, "Open keypad")
        compose.onNodeWithContentDescription("Open keypad").performClick()
        compose.onNodeWithText("Exit").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close keypad").performClick()
        turn(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, 2, "Full screen")
        compose.onNodeWithText("Live").assertIsDisplayed()
    }
}
