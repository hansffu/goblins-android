package io.github.hansffu.goblins

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class ShellTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun opensStartScreenWithoutServer() {
        val title = compose.activity.getString(R.string.app_name)
        compose.onNodeWithText(title).assertIsDisplayed()
    }
}
