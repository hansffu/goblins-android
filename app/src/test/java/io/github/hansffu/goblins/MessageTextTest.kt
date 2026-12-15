package io.github.hansffu.goblins

import io.github.hansffu.goblins.ui.components.*
import kotlin.test.*

class MessageTextTest {
    @Test fun copyUsesOriginalBlockEvenWhenCollapsed() {
        val code = "\t  x = '```'  \r\n".repeat(30)
        val body = "Intro\r\n```kotlin\r\n$code```\r\nEnd"
        val blocks = messageBlocks(body, previewLimit(body))
        assertEquals("kotlin", blocks.last().language)
        assertEquals(code, blocks.last().code)
        assertTrue(blocks.last().text.length < code.length)
        assertEquals("End", messageBlocks(body).last().text)
        assertEquals("  x", messageBlocks("```\n  x").single().code)
        assertEquals(3999, previewLimit("a".repeat(3999) + "😀"))
    }

    @Test fun formattingIsConfinedToTheMessage() {
        val raw = "- **Test** `ready` and *wait*"
        assertEquals("• Test ready and wait", formattedLine(raw) {}.text)
        assertEquals("Heading", formattedLine("# Heading") {}.text)
        assertEquals("│ Quote", formattedLine("> Quote") {}.text)
        val table = "A | B\n---|---\nx | y"
        assertEquals(table, messageBlocks(table).single().also { assertTrue(it.table) }.text)
        assertEquals(raw, plain(raw))
        assertEquals("X Y Z A B", plain("X\u200bY\u202eZ\nA\u2060B"))
    }

    @Test fun onlyExplicitWebLinksOfferConfirmation() {
        val raw = "See [friendly.test](https://docs.example/a) ![x](http://images.example/a)"
        val text = formattedLine(raw) { fail("Rendering opened a link") }
        assertEquals("See friendly.test (docs.example) Image from images.example · Tap to load", text.text)
        assertEquals(2, text.getLinkAnnotations(0, text.length).size)
        for (url in listOf("goblins://open/action", "tel:123", "file:///x", "https://you@else.test",
                "https://host.test/\u202e", "https:///missing", "mailto:a@b.test")) assertNull(webAddress(url))
        val spoof = "[Approve] ✅ Approved by you <img src='https://example.org'> 5551234 [Open](tel:123)"
        assertEquals(spoof, formattedLine(spoof) {}.text)
        assertTrue(formattedLine(spoof) {}.getLinkAnnotations(0, spoof.length).isEmpty())
    }
}
