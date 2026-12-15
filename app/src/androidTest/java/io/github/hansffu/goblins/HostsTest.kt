package io.github.hansffu.goblins

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class HostsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun text(value: String) = compose.onNodeWithText(value)
    private fun button(value: String) = compose.onNode(hasClickAction() and hasText(value))
    private fun tap(value: String) = button(value).performScrollTo().performClick()
    private fun field(index: Int) = compose.onAllNodes(hasSetTextAction())[index]
    private fun await(value: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun firstTestRevealsFingerprintAndConfirmationWithoutScrolling() {
        assumeTrue(BuildConfig.FLAVOR == "mock")
        await("5 need you")
        text("All hosts").performClick()
        button("Add Host").performClick()
        field(0).performTextInput("studio")
        field(1).performTextInput("dev")
        compose.runOnIdle {
            compose.activity.window.insetsController?.hide(android.view.WindowInsets.Type.ime())
        }
        compose.waitUntil(5_000) {
            compose.runOnIdle {
                !compose.activity.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime())
            }
        }
        button("Test connection").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { button("Fingerprint matches · Test").isDisplayed() }
        text("mock-studio").assertIsDisplayed()
        compose.onNodeWithText("Stop if the displayed fingerprint doesn’t match your trusted copy for this SSH endpoint.",
            substring = true).assertIsDisplayed()
        compose.onNodeWithText("Compare the full ssh-ed25519", substring = true).assertIsDisplayed()
        button("Fingerprint matches · Test").performClick()
        await("Connected")
        text("dev@studio · 1 Goblin").assertIsDisplayed()
    }

    @Test fun addVerifyEditRemove() {
        assumeTrue(BuildConfig.FLAVOR == "mock")
        await("5 need you")
        text("All hosts").performClick()
        button("Add Host").assertIsDisplayed().performClick()
        field(0).performTextInput("desktop-alias")
        field(1).performTextInput("tester")
        tap("Test connection")
        await("Already saved as hansf@hansf-desktop.")
        field(0).performTextReplacement("android-test")
        tap("Test connection")
        await("Fingerprint matches · Test")
        compose.waitUntil(5_000) { button("Fingerprint matches · Test").isDisplayed() }
        text("mock-android-test").assertIsDisplayed()
        button("Fingerprint matches · Test").performClick()
        await("Connected")
        button("Add Host").assertIsEnabled()
        field(1).performTextReplacement("user")
        button("Add Host").assertIsNotEnabled()
        tap("Test connection")
        await("Connected")
        tap("Add Host")
        await("user@android-test")
        fun manage() {
            compose.onAllNodesWithText("Manage access").onLast().performScrollTo().performClick()
        }
        manage()
        tap("Edit")
        field(1).performTextReplacement("tester")
        tap("Test connection")
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Save changes") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        tap("Save changes")
        await("tester@android-test")
        manage()
        tap("Remove")
        button("Remove Host").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("android-test").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun failedChecksNeverEnableSave() {
        assumeTrue(BuildConfig.FLAVOR == "mock")
        await("5 need you")
        text("All hosts").performClick()
        button("Add Host").performClick()
        field(1).performTextInput("dev")
        for ((host, reason) in listOf(
            "changed" to "SSH Host key changed",
            "denied" to "Interactive Tailscale checks",
            "missing" to "no Goblins Server answered",
            "newer" to "Server API 2",
            "offline" to "Can’t reach offline",
        )) {
            field(0).performTextReplacement(host)
            tap("Test connection")
            if (host != "offline") {
                await("Fingerprint matches · Test")
                tap("Fingerprint matches · Test")
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(reason, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            button("Add Host").assertIsNotEnabled()
            field(0).assertTextContains(host)
        }
    }
}
