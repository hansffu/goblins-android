package io.github.hansffu.goblins

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class ShellTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun opensStartScreen() {
        val title = compose.activity.getString(R.string.app_name)
        compose.onNodeWithText(title).assertIsDisplayed()
        if (BuildConfig.FLAVOR == "mock") {
            for (host in listOf("desk", "lab")) {
                val label = compose.activity.getString(R.string.connected, host, 1)
                val node = compose.onNodeWithText(label)
                compose.waitUntil(10_000) { node.isDisplayed() }
            }
        }
    }
}
