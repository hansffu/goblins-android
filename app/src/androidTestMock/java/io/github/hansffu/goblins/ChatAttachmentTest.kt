package io.github.hansffu.goblins

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.chat.*
import io.github.hansffu.goblins.conversation.TerminalPage
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.*
import java.io.File
import kotlinx.coroutines.*
import org.junit.*

class ChatAttachmentTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun largeCameraImageCanBeQueuedSentAndOpened() {
        val app = compose.activity.applicationContext
        val dir = File(app.cacheDir, "chat-camera").apply { mkdirs() }
        val capture = File.createTempFile("capture-", ".jpg", dir)
        val server = FakeServer().apply { seedOverview(true, chat = true) }
        val store = ServerStore { listOf(ServerEntry("desk", "desk", "dev")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = ConnectionManager(scope, store, MemoryActions()) { MockTransport(server) }
        try {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.chat-camera", capture)
            val image = Bitmap.createBitmap(4200, 1050, Bitmap.Config.ARGB_8888)
            capture.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            image.recycle()
            compose.waitUntil(5000) { manager.connections.value["desk"] is Connection.Live }
            val live = manager.connections.value["desk"] as Connection.Live
            val page = TerminalPage("desk", live.instance, "s4", live.connectionId, false, acp = true)
            val session = ChatSession(manager, page, false)
            try {
                compose.setContent {
                    var full by remember { mutableStateOf<Inspection?>(null) }
                    Column {
                        val turn = session.screen.turns.lastOrNull()
                        if (turn?.kind == "human") SentMessage(turn.blocks.first().text, session.target) { full = it }
                        if (!session.screen.agent?.queue.isNullOrEmpty()) QueueBox(session)
                        ChatComposer("docs-writer", session)
                    }
                    full?.let { InspectionDialog(it, false) { full = null } }
                }
                compose.runOnIdle { session.foreground(true) }
                compose.waitUntil(5000) { session.screen.enabled }
                compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
                compose.runOnIdle {
                    session.add(Attachment("Photo", capture) { app.contentResolver.prepare(uri, true) })
                }
                compose.waitUntil(10000) { session.draft.ready }
                Assert.assertFalse(capture.exists())
                compose.onNodeWithContentDescription("Remove Photo").assertExists()
                compose.onNodeWithContentDescription("Send").assertIsEnabled().performClick()
                compose.waitUntil(5000) { session.draft.files.isEmpty() && session.screen.agent?.queue?.size == 2 }
                compose.waitUntil(5000) {
                    compose.onAllNodesWithContentDescription("Queued image").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("Queued image").assertIsDisplayed().performClick()
                compose.onNodeWithContentDescription("Back to chat").performClick()
                compose.onNodeWithText("Send all now").performClick()
                compose.waitUntil(5000) {
                    compose.onAllNodesWithContentDescription("Attached image").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription("Attached image").performClick()
                compose.onNodeWithContentDescription("Back to chat").assertIsDisplayed().performClick()
            } finally {
                compose.runOnIdle { session.viewModelScope.cancel() }
            }
        } finally {
            capture.delete()
            manager.close()
            scope.cancel()
        }
    }
}
