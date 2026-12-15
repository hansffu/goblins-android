package io.github.hansffu.goblins

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.domain.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Pass -e homeScreenshots true to save Home scenarios in the mock app cache. */
class HomeStatesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun noEntries() = checkState("no-entries", null, "Add Host")
    @Test fun connecting() = checkState("connecting", Connection.Connecting(), "Connecting to your Hosts…")
    @Test fun offline() = checkState("offline", Connection.Offline, "No Servers connected")
    @Test fun empty() = checkState("empty", Connection.Live("i", emptyList(), emptyList(), emptyList(),
        MailboxFreshness.CURRENT), "No Goblins running on hansf-desktop")

    @Test fun bothKinds() {
        fun id(key: String) = ItemId("desk", key)
        val agent = Goblin(id("s"), "backend", "codex", Activity.WORKING, id("/work/api"),
            Raid(id("r"), "release", false), "qa", false, hasCheckout = true)
        val request = HostRequest(id("p"), agent.id, "pending", RequestKind.PACKAGE)
        val question = Conversation(id("t"), agent.id, "blocking", listOf(Message(id("m"), "?", false)), "", true)
        checkState("both", Connection.Live("i", listOf(agent), listOf(request), listOf(question),
            MailboxFreshness.CURRENT), "2 need you")
        compose.onNode(hasText("Question") and hasText("Host request")).assertIsDisplayed()
    }

    private fun checkState(name: String, connection: Connection?, expected: String) {
        val entry = ServerEntry("desk", "hansf-desktop", "dev")
        val state = if (connection == null) Overview(emptyList(), emptyMap())
            else Overview(listOf(entry), mapOf(entry.id to connection))
        compose.setContent {
            MaterialTheme(colorScheme = palette) {
                Surface(Modifier.fillMaxSize(), color = palette.background) {
                    Column(Modifier.safeDrawingPadding()) {
                        Box(Modifier.weight(1f)) { ShellUi(state, {}, {}).HomeScreen {} }
                        Tabs(false, state.waiting.size) {}
                    }
                }
            }
        }
        compose.onNodeWithText(expected).assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("homeScreenshots") == "true") {
            val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
            File(dir, "home-$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }
}
