package io.github.hansffu.goblins

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.RpcStream
import io.github.hansffu.goblins.sync.*
import java.io.*
import kotlinx.coroutines.*
import org.junit.*

class TerminalScrollTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun gridResizesOnlyAfterSettlingAndPansBelowTwelveRows() {
        val host = FakeServer().apply { seedOverview(true) }
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = ConnectionManager(scope, store, MemoryActions()) { MockTransport(host) }
        compose.waitUntil(5000) { manager.connections.value["desk"] is Connection.Live }
        val live = manager.connections.value["desk"] as Connection.Live
        val vm = TerminalSession(manager, ItemId("desk", "s1"), live.instance, false, live.connectionId)
        try {
            // Vary only the available height, independent of the installed keyboard.
            val bottom = mutableStateOf(0.dp)
            compose.setContent {
                Box(Modifier.padding(bottom = bottom.value)) {
                    TerminalScreen("test", "desk", "working", null, vm) {}
                }
            }
            compose.waitUntil(5000) { vm.frame.value != null }
            val initial = vm.frame.value!!
            val line = with(compose.density) { TerminalFont(11.sp.toPx()).height.toDp() }
            fun fit(rows: Int) {
                compose.runOnIdle { bottom.value = line * (initial.rows - rows) }
                compose.waitForIdle()
            }
            fit(12)
            fit(initial.rows)
            compose.mainClock.advanceTimeBy(500)
            Assert.assertEquals(0, host.resizeRequests)

            fit(11)
            compose.mainClock.advanceTimeBy(500)
            val hint = compose.onNodeWithText("Too short to resize", substring = true)
            hint.assertIsDisplayed()
            Assert.assertEquals(0, host.resizeRequests)
            // Start clear of the hint surface and its touch target.
            val hintBottom = hint.fetchSemanticsNode().boundsInRoot.bottom
            val rowHeight = with(compose.density) { line.toPx() }
            compose.onRoot().performTouchInput {
                swipeDown(hintBottom + 2 * rowHeight, hintBottom + 7 * rowHeight)
            }
            hint.assertDoesNotExist()

            fit(12)
            compose.waitUntil(5000) { vm.frame.value?.rows == 12 }
            compose.onNodeWithText("${initial.cols} × 12").assertIsDisplayed()
            Assert.assertEquals(1, host.resizeRequests)
            compose.mainClock.advanceTimeBy(1600)
            compose.onNodeWithText("${initial.cols} × 12").assertDoesNotExist()

            fit(initial.rows)
            compose.waitUntil(5000) { vm.frame.value?.rows == initial.rows }
            Assert.assertEquals(initial.cols, vm.frame.value?.cols)
            Assert.assertEquals(2, host.resizeRequests)
        } finally {
            vm.viewModelScope.cancel()
            manager.close()
            scope.cancel()
        }
    }

    @Test fun swipesReachFullscreenProgramAndReturnToLocalHistory() {
        val host = FakeServer().apply { seedOverview(true) }
        val store = ServerStore { listOf(ServerEntry("desk", "home", "dev")) }
        val sent = ByteArrayOutputStream()
        val stream = PipedInputStream(16384)
        val source = PipedOutputStream(stream)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = ConnectionManager(scope, store, MemoryActions()) {
            object : TerminalTransport, RpcStream by host.connect() {
                override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel {
                    host.setTerminalAttached(session, true)
                    source.write(ByteArray(4))
                    source.write("line\r\n".repeat(size.rows + 20).encodeToByteArray())
                    source.write("\u001b[?1049h\u001b[?1003h\u001b[?1006h".encodeToByteArray())
                    source.flush()
                    return object : TerminalChannel {
                        override val input = stream
                        override val output = sent
                        override val exitStatus = 0
                        override fun close() = source.close()
                    }
                }
            }
        }
        compose.waitUntil(5000) { manager.connections.value["desk"] is Connection.Live }
        val live = manager.connections.value["desk"] as Connection.Live
        val vm = TerminalSession(manager, ItemId("desk", "s2"), live.instance, false, live.connectionId)
        try {
            compose.setContent { TerminalScreen("test", "desk", "working", null, vm) {} }
            compose.waitUntil(5000) { vm.frame.value?.acceptsWheel == true }
            val screen = compose.onRoot()
            screen.performTouchInput { swipeDown(top + height * .25f, top + height * .65f) }
            compose.waitUntil(3000) { sent.toString().contains("\u001b[<64;") }
            screen.performTouchInput { swipeUp(top + height * .65f, top + height * .25f) }
            compose.waitUntil(3000) { sent.toString().contains("\u001b[<65;") }
            compose.onNodeWithText("PgUp").performScrollTo().performClick()
            compose.onNodeWithText("PgDn").performScrollTo().performClick()
            compose.waitUntil(3000) { sent.toString().contains("\u001b[5~\u001b[6~") }

            compose.onNodeWithContentDescription("Full screen").performClick()
            compose.onNodeWithContentDescription("Open keypad").performClick()
            compose.onNodeWithText("PgUp").performClick().performClick()
            compose.waitUntil(3000) { sent.toString().contains("\u001b[5~\u001b[5~") }
            sent.reset()
            compose.runOnIdle {
                compose.activity.getSystemService(ClipboardManager::class.java)!!
                    .setPrimaryClip(ClipData.newPlainText("test", "one\ntwo"))
            }
            compose.onNodeWithText("Paste").performClick()
            compose.onNodeWithText("Paste 2 lines?").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithContentDescription("Open keypad").performClick()
            compose.onNodeWithText("Exit").performClick()
            compose.onNodeWithContentDescription("Full screen").assertIsDisplayed()
            Assert.assertEquals(0, sent.size())

            source.write("\u001b[?1003l\u001b[?1049l".encodeToByteArray())
            source.flush()
            compose.waitUntil(5000) { vm.frame.value?.acceptsWheel == false }
            sent.reset()
            screen.performTouchInput { swipeDown(top + height * .25f, top + height * .65f) }
            compose.waitUntil(3000) { vm.frame.value?.atBottom == false }
            Assert.assertEquals(0, sent.size())
        } finally {
            vm.viewModelScope.cancel()
            manager.close()
            scope.cancel()
        }
    }
}
