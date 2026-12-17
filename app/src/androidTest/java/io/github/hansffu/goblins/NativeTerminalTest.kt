package io.github.hansffu.goblins

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeTerminalTest {
    @Test fun wheelFollowsFullscreenTrackingAndRespectsCellPosition() {
        NativeTerminal(byteArrayOf(), 80, 24).use { vt ->
            fun wheel(lines: Int) = vt.wheel(lines, 6, 9, 18, 32).decodeToString()
            fun feed(modes: String) { vt.feed(modes.encodeToByteArray()) }
            assertFalse(vt.frame().acceptsWheel)
            feed("\u001b[?1002h\u001b[?1006h")
            assertEquals("", wheel(1)) // Primary scrollback remains local.
            feed("\u001b[?1049h")
            assertTrue(vt.frame().acceptsWheel)
            assertEquals("\u001b[<64;7;10M".repeat(2), wheel(2))
            assertEquals("\u001b[<65;7;10M", wheel(-1))
            feed("\u001b[?1002l")
            assertFalse(vt.frame().acceptsWheel)
            assertEquals("", wheel(1))
            feed("\u001b[?1000h\u001b[?1006l")
            assertEquals("\u001b[M\u0060'*", wheel(1))
            feed("\u001b[?1049l")
            assertFalse(vt.frame().acceptsWheel)
            assertEquals("", wheel(-1))
            assertEquals("\u001b[5~", vt.key("PageUp", false).decodeToString())
            assertEquals("\u001b[6~", vt.key("PageDown", false).decodeToString())
        }
    }

    @Test
    fun restoresSnapshotAndApplicationCursorModeAtNewSize() {
        // libghostty-vt 1.1.0 snapshot of a 20x3 terminal after "hello" and CSI ? 1 h.
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val snapshot = assets.open("hello-vt-1.1.0.snapshot").use { it.readBytes() }
        NativeTerminal(snapshot, 25, 5).use { vt ->
            val frame = vt.frame()
            assertEquals(25, frame.cols)
            assertEquals(5, frame.rows)
            assertEquals("hello", frame.cells.joinToString("") { it.text })
            assertEquals(5, frame.cursorX)
            assertEquals(0, frame.cursorY)
            assertEquals("\u001bOB", vt.key("Down", false).decodeToString())
        }
    }

    @Test
    fun resizeReportsNewDimensionsOnlyWhileMode2048IsEnabled() {
        NativeTerminal(byteArrayOf(), 20, 4).use { vt ->
            vt.feed("\u001b[?2048h".encodeToByteArray())
            assertEquals("\u001b[48;5;25;0;0t", vt.resize(25, 5).decodeToString())
            vt.feed("\u001b[?2048l".encodeToByteArray())
            assertTrue(vt.resize(20, 4).isEmpty())
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidSnapshot() {
        NativeTerminal(byteArrayOf(1, 2, 3), 20, 4).close()
    }

    @Test
    fun respondsToQueriesAndTracksInputModes() {
        NativeTerminal(byteArrayOf(), 20, 4).use { vt ->
            assertEquals("\u001b[1;1R\u001b[0n", vt.feed("\u001b[6n\u001b[5n".encodeToByteArray()).decodeToString())
            assertEquals("\u001b[B", vt.key("Down", false).decodeToString())
            assertEquals("\r", vt.key("Enter", false).decodeToString())
            assertEquals("\u001b[Z", vt.key("ShiftTab", false).decodeToString())
            assertEquals("\u0003", vt.key("c", true).decodeToString())
            assertEquals("é", vt.paste("é").decodeToString())
            vt.feed("\u001b[?1h\u001b[?2004h".encodeToByteArray())
            assertEquals("\u001bOB", vt.key("Down", false).decodeToString())
            assertEquals("\u001b[200~é\u001b[201~", vt.paste("é").decodeToString())
        }
    }

    @Test
    fun rendersUnicodeAndStylesAndScrollsHistory() {
        NativeTerminal(byteArrayOf(), 20, 3).use { vt ->
            vt.feed("\u001b[1;4;38;2;1;2;3m😀\u001b[0m".encodeToByteArray())
            val frame = vt.frame()
            val first = frame.cells.first()
            assertEquals("😀", first.text)
            assertTrue(first.bold && first.underline)
            assertEquals(0xff010203.toInt(), first.fg)
            assertEquals(0xff080b09.toInt(), first.bg)
            assertEquals(2, frame.cursorX)
            vt.feed("\r\n1\r\n2\r\n3".encodeToByteArray())
            vt.scroll(1)
            assertFalse(vt.frame().atBottom)
            vt.feed("\r\n4".encodeToByteArray())
            assertEquals(first, vt.frame().cells.first())
            vt.scroll(Int.MIN_VALUE)
            assertTrue(vt.frame().atBottom)
            vt.resize(25, 5)
            assertEquals(25, vt.frame().cols)
            assertEquals(5, vt.frame().rows)
        }
    }
}
