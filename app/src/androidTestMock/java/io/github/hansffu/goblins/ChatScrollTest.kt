package io.github.hansffu.goblins

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.chat.*
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.*
import kotlinx.coroutines.*
import org.junit.*

class ChatScrollTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun prependingLargePageKeepsReadingPositionEvenWhenHistoryButtonIsVisible() = prepend(false)

    @Test fun pageArrivingDuringScrollWaitsForGestureToFinish() = prepend(true)

    private fun prepend(duringScroll: Boolean) {
        fun turn(id: Int) = Turn("t$id", "human", false, List(10) {
            Block("b$id-$it", "assistant", 1, "Reply $id-$it", false)
        })
        var loaded by mutableStateOf(false)
        lateinit var list: LazyListState
        lateinit var scope: CoroutineScope
        compose.setContent {
            list = rememberLazyListState()
            scope = rememberCoroutineScope()
            val history = remember { HistoryAnchor() }
            val turns = if (loaded) (0..20).map(::turn) else listOf(turn(20))
            val cursor = if (loaded) "older" else "first"
            val rows = history.display(list, turns, cursor, false).rows
            LazyColumn(Modifier.height(300.dp), state = list,
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item("history") { Text("Older turns", Modifier.height(48.dp)) }
                items(rows, key = { it.key }) { Text(it.block!!.text, Modifier.height(48.dp)) }
            }
        }
        fun position() = compose.onNodeWithText("Reply 20-0").fetchSemanticsNode().boundsInRoot.top
        val finish = CompletableDeferred<Unit>()
        if (duringScroll) compose.runOnIdle {
            scope.launch {
                list.scroll {
                    scrollBy(20f)
                    finish.await()
                    scrollBy(10f)
                }
            }
        }
        val before = position()
        compose.runOnIdle { loaded = true }
        if (duringScroll) compose.runOnIdle {
            Assert.assertTrue(list.isScrollInProgress)
            Assert.assertEquals(11, list.layoutInfo.totalItemsCount)
            finish.complete(Unit)
        }
        compose.waitForIdle()
        Assert.assertEquals(211, list.layoutInfo.totalItemsCount)
        Assert.assertEquals(if (duringScroll) before - 10f else before, position(), 1f)
    }

    @Test fun sandboxImageDoesNotMoveTextWhenItArrives() {
        val server = FakeServer().apply { seedOverview(true, chat = true) }
        val store = ServerStore { listOf(ServerEntry("desk", "desk", "dev")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val resources = compose.activity.resources
        val manager = ConnectionManager(scope, store, MemoryActions()) { MockTransport(server, resources = resources) }
        try {
            compose.waitUntil(5000) { manager.connections.value["desk"] is Connection.Live }
            val live = manager.connections.value["desk"] as Connection.Live
            val endpoint = checkNotNull(manager.terminal(ItemId("desk", "s4"), live.instance, acp = true))
            var ready by mutableStateOf(false)
            compose.setContent {
                Column {
                    ChatImage("Chart", "/tmp/goblin.png", if (ready) endpoint else null) {}
                    Text("After chart")
                }
            }
            fun position() = compose.onNodeWithText("After chart").fetchSemanticsNode().boundsInRoot.top
            val before = position()
            compose.runOnIdle { ready = true }
            compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("Chart").fetchSemanticsNodes().isNotEmpty() }
            Assert.assertEquals(before, position(), 1f)
        } finally {
            manager.close()
            scope.cancel()
        }
    }
}
