package io.github.hansffu.goblins

import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.navigation.item
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ColdStartTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun opensItemOnCreateAndIgnoresHistoryReplay() {
        assumeTrue(BuildConfig.FLAVOR == "mock")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java)
            .setAction("io.github.hansffu.goblins.OPEN_ITEM")
            .putExtra("entry", "desk").putExtra("instance", "i1")
            .putExtra("kind", "conversation").putExtra("goblin", "s2").putExtra("item", "c1")
        assertNull(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).item())
        ActivityScenario.launch<MainActivity>(intent).use {
            compose.waitUntil(10_000) { compose.onNodeWithText("Pool swap + integration tests").isDisplayed() }
            compose.onNodeWithContentDescription("Resolve").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("api-refactor").assertIsDisplayed()
        }
    }
}
