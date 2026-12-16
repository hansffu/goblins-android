package io.github.hansffu.goblins

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.hansffu.goblins.domain.Connection
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class TailnetHostsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun tap(label: String) =
        compose.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()

    @Test fun oneLoginAddsTwoComputersAndKeepsPinsSeparate() {
        val store = (compose.activity.application as GoblinsApplication).store
        compose.waitUntil(10_000) { compose.onNodeWithText("All hosts").isDisplayed() }
        val names = listOf("studio.mock.ts.net", "lab.mock.ts.net")
        assumeTrue(store.hosts.value.orEmpty().none { it.label in names })
        try {
            compose.onNodeWithText("All hosts").performClick()
            for ((index, name) in names.withIndex()) {
                compose.onNode(hasText("Add Host") and hasClickAction()).performClick()
                if (index == 0) tap("Sign in to Tailscale")
                else compose.onNodeWithText("Sign in to Tailscale").assertDoesNotExist()
                tap("Select computer")
                compose.onNodeWithText("Offline").assertExists()
                compose.onNodeWithText(name).performClick()
                compose.onNode(hasSetTextAction()).performTextInput("dev")
                tap("Test connection")
                compose.waitUntil(10_000) { compose.onNodeWithText("mock-$name").isDisplayed() }
                tap("Fingerprint matches · Test")
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasText("Add Host") and hasClickAction() and isEnabled())
                        .fetchSemanticsNodes().isNotEmpty()
                }
                tap("Add Host")
                compose.waitUntil(10_000) { store.hosts.value.orEmpty().any { it.embedded && it.label == name } }
                compose.waitUntil(10_000) { compose.onNodeWithText("Hosts").isDisplayed() }
            }
            val ids = store.hosts.value.orEmpty().filter { it.label in names }.map { it.id }
            fun bothLive() = ids.all { store.manager.connections.value[it] is Connection.Live }
            compose.waitUntil(10_000) { bothLive() }
            tap("Sign out")
            compose.onNodeWithText("Sign out of Tailscale").performClick()
            compose.waitUntil(5_000) { compose.onNodeWithText("Sign in to Tailscale").isDisplayed() }
            compose.waitUntil(10_000) { ids.all { store.manager.connections.value[it] == Connection.Offline } }
            tap("Sign in to Tailscale")
            compose.waitUntil(10_000) { bothLive() }
        } finally {
            runBlocking {
                store.hosts.value.orEmpty().filter { it.label in names }.forEach { store.change(it.entry(), null) }
                store.backend.tailnet.signOut()
            }
        }
    }
}
