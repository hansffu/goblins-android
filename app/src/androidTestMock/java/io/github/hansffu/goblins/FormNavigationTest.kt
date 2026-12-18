package io.github.hansffu.goblins

import android.view.WindowInsets
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FormNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun text(label: String) = compose.onNodeWithText(label)
    private fun await(label: String) = compose.waitUntil(8000) { text(label).isDisplayed() }

    private fun checkForm() {
        compose.waitUntil(5000) {
            compose.runOnIdle {
                !compose.activity.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.ime())
            }
        }
        text("Inbox").assertDoesNotExist()
        text("Goblins").assertDoesNotExist()
    }

    private fun type(value: String) {
        val field = compose.onAllNodes(hasSetTextAction()).onFirst()
        field.performTextReplacement(value)
        compose.runOnIdle { compose.activity.window.insetsController?.hide(WindowInsets.Type.ime()) }
        checkForm()
        field.assertTextContains(value)
    }

    private fun leave() {
        compose.onNodeWithContentDescription("Back").performClick()
        text("Inbox").assertIsDisplayed()
        text("Goblins").assertIsSelected()
    }

    @Test fun hostEditorsHideTabsUntilBack() {
        await("5 need you")
        text("All hosts").performClick()
        text("Add Host").performClick()
        type("studio")
        leave()
        compose.onAllNodesWithText("Manage access").onFirst().performScrollTo().performClick()
        text("Edit").performScrollTo().performClick()
        type("edited-host")
        leave()
    }

    @Test fun startWorkHidesTabsThroughRunAndOutcome() {
        await("5 need you")
        val app = compose.activity.application as GoblinsApplication
        val server = app.store.backend.hosts.getValue("hansf-desktop")
        compose.onNodeWithContentDescription("Start work").performClick()
        text("Inbox").assertIsDisplayed()
        text("/work/goblins").performScrollTo().performClick()
        type("Keep this task")
        compose.waitUntil(8000) { compose.onAllNodes(hasText("Run") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        val starts = server.starts
        server.stopOnStart = true
        server.delayNext = "sessions.start"
        try {
            text("Run").performClick()
            compose.waitUntil(8000) { server.delayNext == null }
            await("Running…")
            checkForm()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            text("Running…").assertIsDisplayed()
            server.releaseReply()
            await("Partly done")
            checkForm()
            text("Keep this task").assertIsDisplayed()
            assertEquals(starts + 1, server.starts)
            leave()
        } finally {
            server.stopOnStart = false
            server.delayNext = null
        }
    }
}
