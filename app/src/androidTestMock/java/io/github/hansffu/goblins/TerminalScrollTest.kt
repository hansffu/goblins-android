package io.github.hansffu.goblins

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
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
