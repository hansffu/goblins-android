package io.github.hansffu.goblins

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ShellTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun text(label: String) = compose.onNodeWithText(label)
    private fun tap(label: String) = text(label).performClick()
    private fun tab(title: String) = compose.onNode(hasText(title) and hasClickAction())
    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun populated() {
        assumeTrue(BuildConfig.FLAVOR == "mock")
        compose.waitUntil(10_000) { text("5 need you").isDisplayed() }
    }

    @Test fun launcherAndTabCounts() {
        compose.onAllNodes(hasClickAction() and hasText("Goblins")).assertCountEquals(1)
        if (BuildConfig.FLAVOR == "real") {
            compose.onNodeWithTag("inbox-badge", useUnmergedTree = true).assertDoesNotExist()
            text("Inbox").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            text("Add Host").assertIsDisplayed()
            tap("Inbox")
            text("Add Host").assertIsDisplayed().performClick()
            text("Tailscale SSH").assertIsDisplayed()
            return
        }
        populated()
        compose.onNodeWithText("8").assertDoesNotExist()
        compose.onNodeWithTag("inbox-badge", useUnmergedTree = true).assertIsDisplayed()
        text("Inbox").assert(hasStateDescription("5 need you, 3 unread"))
        tap("All hosts")
        text("1 needs attention").assertIsDisplayed()
        text("build-box").performScrollTo().assertIsDisplayed()
        back()
        tap("5 need you")
        text("NEEDS YOU · 5").assertIsDisplayed()
        tap("Pool swap + integration tests")
        compose.onNodeWithContentDescription("Resolve").assertIsDisplayed()
        tab("Inbox").assertIsSelected()
        tab("Goblins").performClick()
        text("5 need you").assertIsDisplayed()
        tap("Inbox")
        text("All 8").assertIsSelected()
        text("NEEDS YOU · 5").assertIsDisplayed()
    }

    @Test fun searchRestoresQueryAndUsesSelectedHost() {
        populated()
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("NAVIGATION")
        text("Navigation review").performScrollTo().performClick()
        text("hetzner-1").assertIsDisplayed()
        compose.waitUntil(5_000) {
            compose.runOnIdle {
                !compose.activity.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.ime())
            }
        }
        back()
        compose.onNode(hasSetTextAction()).assertTextContains("NAVIGATION")
        compose.onNode(hasSetTextAction()).performTextReplacement("goblins-docs")
        compose.onNode(hasText("goblins-docs") and hasText("hansf-desktop · /work/goblins-docs"))
            .performScrollTo().performClick()
        text("hansf-desktop").assertIsDisplayed()
        text("Configuration").assertIsDisplayed()
    }

    @Test fun tabResetsAndStaleBackCannotPopParentOrRoot() {
        populated()
        tap("api-refactor")
        tap("Inbox")
        compose.onNode(hasText("Goblins") and hasClickAction()).performClick()
        text("5 need you").assertIsDisplayed()
        tap("api-refactor")
        tap("Pool swap + integration tests")
        fun doubleBack() {
            val click = checkNotNull(compose.onNodeWithContentDescription("Back")
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            compose.mainClock.autoAdvance = false
            try {
                compose.runOnUiThread { click() }
                compose.mainClock.advanceTimeByFrame()
                compose.runOnUiThread { click() }
            } finally {
                compose.mainClock.autoAdvance = true
            }
            compose.waitForIdle()
        }
        doubleBack()
        text("api-refactor").assertIsDisplayed()
        doubleBack()
        text("5 need you").assertIsDisplayed()
    }

    @Test fun tabTapsResetBothOverviews() {
        populated()
        text("shell").performScrollTo().assertIsDisplayed()
        tab("Goblins").assertIsSelected().performClick()
        text("All hosts").assertIsDisplayed()
        text("shell").performScrollTo()
        tap("Inbox")
        text("History").performScrollTo().performClick()
        tab("Inbox").performClick()
        text("All 8").assertIsSelected().assertIsDisplayed()
        text("Typography").performScrollTo()
        tab("Inbox").performClick()
        text("NEEDS YOU · 5").assertIsDisplayed()
        tab("Goblins").performClick()
        text("All hosts").assertIsDisplayed()
    }

    @Test fun backRestoresScrolledConversationsAndTabResetKeepsDraft() {
        populated()
        tap("Inbox")
        text("Conversations 6").performScrollTo().performClick()
        val row = text("Typography").performScrollTo().assertIsDisplayed()
        val before = row.fetchSemanticsNode().positionInRoot.y
        row.performClick()
        compose.onNodeWithContentDescription("Resolve").assertIsDisplayed()
        back()
        text("Conversations 6").assertIsSelected()
        org.junit.Assert.assertEquals(before, row.fetchSemanticsNode().positionInRoot.y, 1f)
        row.performClick()
        val field = compose.onNode(hasSetTextAction())
        field.performClick().performTextReplacement("Unsent")
        compose.waitUntil(5000) { !tab("Inbox").isDisplayed() }
        back()
        compose.waitUntil(5000) { tab("Inbox").isDisplayed() }
        tab("Inbox").performClick()
        text("All 8").assertIsSelected()
        row.performScrollTo().performClick()
        field.assertTextContains("Unsent").performTextClearance()
    }

    @Test fun raidMemberAndPreset() {
        populated()
        tap("release-2-4")
        tap("api-refactor")
        tap("Message")
        text("Pool swap + integration tests").assertIsDisplayed()
        back()
        text("View messages with Members").performScrollTo().assertIsDisplayed()
        back()
        text("Invite to Raid").performScrollTo().performClick()
        text("Start a new Goblin in this Raid").performScrollTo().performClick()
        tap("goblins-docs")
        text("release-2-4").assertIsDisplayed()
    }

    private fun deliver(kind: String, goblin: String, id: String, instance: String = "i1", approval: String? = null) {
        compose.runOnUiThread {
            val activity = compose.activity
            activity.startActivity(Intent(activity, MainActivity::class.java)
                .setAction("io.github.hansffu.goblins.OPEN_ITEM")
                .putExtra("entry", "desk").putExtra("instance", instance)
                .apply { if (approval != null) putExtra("approval", approval) }
                .putExtra("kind", kind).putExtra("goblin", goblin).putExtra("item", id))
        }
        compose.waitForIdle()
    }

    @Test fun notificationParentsAndReplacementGuard() {
        populated()
        tap("Inbox")
        text("History").performScrollTo().performClick()
        deliver("conversation", "s2", "c1")
        compose.waitUntil(5_000) { text("Pool swap + integration tests").isDisplayed() }
        tab("Inbox").assertIsSelected()
        back()
        text("All 8").assertIsSelected()
        text("History").performScrollTo().performClick()
        deliver("request", "s3", "p3")
        compose.waitUntil(5_000) { text("Open this request from Inbox to check its details.").isDisplayed() }
        text("Approve").assertDoesNotExist()
        text("Deny").assertDoesNotExist()
        compose.onNodeWithText("replaced", substring = true).assertDoesNotExist()
        tap("Back to Inbox")
        text("NEEDS YOU · 5").assertIsDisplayed()
        deliver("request", "s3", "p3", approval = "old")
        compose.waitUntil(5_000) { text("A new request replaced this one. Review it in Inbox.").isDisplayed() }
        text("Approve").assertDoesNotExist()
        text("Deny").assertDoesNotExist()
        tap("Back to Inbox")
        text("NEEDS YOU · 5").assertIsDisplayed()
        deliver("request", "s3", "p3", approval = "approval-3")
        compose.waitUntil(5_000) { text("Approve").isDisplayed() }
        compose.onNodeWithContentDescription("pandoc").assertIsDisplayed()
        tab("Inbox").assertIsSelected()
        text("Deny").assertIsEnabled()
        back()
        text("NEEDS YOU · 5").assertIsDisplayed()
        deliver("conversation", "s2", "c1", "old")
        compose.waitUntil(5_000) { compose.onNodeWithText("This item is unavailable", substring = true).isDisplayed() }
    }

    @Test fun historyReviewReturnsToFilteredInbox() {
        populated()
        tap("Inbox")
        compose.onNodeWithText("History").performScrollTo().performClick()
        text("Package graphviz").performScrollTo().performClick()
        tab("Inbox").assertIsSelected()
        text("Denied").assertIsDisplayed()
        text("Approve").assertDoesNotExist()
        text("Deny").assertDoesNotExist()
        back()
        text("History").assertIsSelected()
        text("Package graphviz").assertIsDisplayed()
    }
}
