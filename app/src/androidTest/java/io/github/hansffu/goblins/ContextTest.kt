package io.github.hansffu.goblins

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.ui.components.ContextLine
import io.github.hansffu.goblins.ui.components.context
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ContextTest {
    @get:Rule val compose = createComposeRule()

    @Test fun longMiddleLeavesHostAndRaidVisibleAtDoubleFontScale() {
        val goblin = Goblin(ItemId("d", "s1"), "lead", "review-bot", Activity.IDLE,
            ItemId("d", "/work/" + "repository".repeat(12)), Raid(ItemId("d", "r"), "release", false),
            null, false, "fix/" + "branch".repeat(14))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Column(Modifier.width(280.dp)) { ContextLine(goblin, "Desktop") }
            }
        }
        compose.onNodeWithContentDescription(goblin.context("Desktop")).assertIsDisplayed()
        fun checkText(matcher: SemanticsMatcher, truncated: Boolean) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNode(matcher, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(1, layouts.single().lineCount)
            assertEquals(truncated, layouts.single().isLineEllipsized(0))
        }
        checkText(hasText("Desktop"), false)
        checkText(hasText(" · release"), false)
        checkText(hasText("repository", substring = true), true)
    }
}
