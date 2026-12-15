package io.github.hansffu.goblins

import io.github.hansffu.goblins.ui.components.visibleLine
import kotlin.test.*

class CommandBlockTest {
    @Test fun literalAndMarkedCharactersStayDistinct() {
        val raw = "  echo U+202E\t\u202e\u200b\u0430\u0000\uD83D\uDE03  "
        val line = visibleLine(raw)
        assertEquals("⟦·⟧⟦·⟧echo U+202E⟦⇥⟧⟦U+202E⟧⟦U+200B⟧⟦U+0430⟧⟦U+0000⟧⟦U+1F603⟧⟦·⟧⟦·⟧", line.text.text)
        assertEquals(10, line.text.spanStyles.size)
        assertEquals(10, line.count)
        assertContains(line.spoken, "2 spaces")
        assertContains(line.spoken, "U+202E,")
        assertContains(line.spoken, "zero-width space, U+200B")
        assertFalse(line.spoken.contains('\u202e'))
        assertFalse(line.spoken.contains('\u200b'))
        assertEquals("⟦·⟧/a⟦·⟧⟦·⟧b c", visibleLine(" /a  b c").text.text)
        assertEquals("echo ⟦U+27E6⟧U+202E⟦U+27E7⟧", visibleLine("echo ⟦U+202E⟧").text.text)
    }
}
