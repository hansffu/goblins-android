package io.github.hansffu.goblins

import android.view.View
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TerminalInputTest {
    @get:Rule val compose = createComposeRule()

    private fun input(check: TerminalInput.(line: () -> String) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            var line = "$ "
            TerminalInput(View(instrumentation.targetContext), { line = line.dropLast(1) }, { line += it }, { _, _, _ -> })
                .check { line }
        }
    }

    @Test fun composingTextShowsAtOnceAndIsSentOnce() = input { line ->
        setComposingText("he", 1)
        assertEquals("$ he", line())
        setComposingText("hello", 1)
        finishComposingText()
        commitText(" ", 1)
        assertEquals("$ hello ", line())
    }

    @Test fun correctionsReplaceTheWord() = input { line ->
        setComposingText("say teh", 1)
        commitText("say the ", 1)
        assertEquals("$ say the ", line())
        // Undo the correction as keyboards do.
        beginBatchEdit()
        deleteSurroundingText(4, 0)
        commitText("teh ", 1)
        endBatchEdit()
        assertEquals("$ say teh ", line())
        setComposingRegion(4, 7)
        setComposingText("ten", 1)
        assertEquals("$ say ten ", line())
    }

    @Test fun backspaceAndKeyEventsStayInStep() = input { line ->
        setComposingText("ab", 1)
        append("1")
        delete()
        delete()
        assertEquals("$ a", line())
        clear()
        deleteSurroundingText(1, 0)
        delete()
        assertEquals("$", line())
        commitText("x", 1)
        assertEquals("\$x", line())
        performEditorAction(0)
        assertEquals("\$x\n", line())
    }

    @Test fun heldArrowRepeatsAndTapPressesOnce() {
        var presses = 0
        compose.setContent { Row(Modifier.height(44.dp)) { TerminalButton("Up", true, 40.dp) { presses++ } } }
        val up = compose.onNodeWithContentDescription("Up")
        up.performClick()
        compose.runOnIdle { assertEquals(1, presses) }
        compose.mainClock.autoAdvance = false
        up.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        val held = presses
        assertTrue("$held", held in 8..13)
        up.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(held, presses)
        compose.mainClock.autoAdvance = true
        up.performClick()
        compose.runOnIdle { assertEquals(held + 1, presses) }
    }
}
