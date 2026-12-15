package io.github.hansffu.goblins

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class LastHostTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun removingLastHostReturnsToEmptyHomeAndInbox() {
        val store = (compose.activity.application as GoblinsApplication).store
        compose.waitUntil(10_000) { compose.onNodeWithText("5 need you").isDisplayed() }
        val rows = checkNotNull(store.hosts.value)
        // Only exercise removal on the three unmodified mock fixtures.
        assumeTrue(rows.map { it.entry() } == Backend().seed.map { it.entry() })
        try {
            compose.onNodeWithText("All hosts").performClick()
            for (row in rows.reversed()) {
                compose.onAllNodesWithText("Manage access").onLast().performScrollTo().performClick()
                compose.onNodeWithText("Remove").performScrollTo().performClick()
                compose.onNodeWithText("Remove Host").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText(row.label).fetchSemanticsNodes().isEmpty()
                }
            }
            val empty = "Add a Host to see its Goblins and anything waiting for you."
            compose.waitUntil(5_000) { compose.onNodeWithText(empty).isDisplayed() }
            compose.onNodeWithText("All hosts").assertDoesNotExist()
            compose.onNodeWithText("Add Host").assertIsDisplayed()
            compose.onNodeWithText("Inbox").performClick()
            compose.onNodeWithText(empty).assertIsDisplayed()
            compose.onNodeWithText("Add Host").assertIsDisplayed()
            compose.onNodeWithTag("inbox-badge", useUnmergedTree = true).assertDoesNotExist()
        } finally {
            runBlocking {
                for (row in rows) {
                    if (store.hosts.value.orEmpty().none { it.id == row.id }) assertNull(store.change(null, row))
                }
            }
        }
    }
}
