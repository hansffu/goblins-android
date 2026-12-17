package io.github.hansffu.goblins

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class BackgroundDisclosureTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun explainsMissedAlertsAndRecoveryOnlyOnHosts() {
        val disclosure = "Android can pause Goblins in the background. " +
            "You may miss alerts until you open the app again. Check your Inbox for anything waiting."
        compose.waitUntil(10_000) { compose.onNodeWithText("All hosts").isDisplayed() }
        compose.onNodeWithText(disclosure).assertDoesNotExist()
        compose.onNodeWithText("All hosts").performClick()
        compose.onNodeWithText(disclosure).assertIsDisplayed()
        compose.onNodeWithText("Inbox").performClick()
        compose.onNodeWithText("Needs you ", substring = true).assertIsDisplayed()
        compose.onNodeWithText(disclosure).assertDoesNotExist()
        compose.onNodeWithText("Notifications may be missing").assertDoesNotExist()
    }
}
