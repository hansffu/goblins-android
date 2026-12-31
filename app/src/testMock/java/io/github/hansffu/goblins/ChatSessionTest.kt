@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.hansffu.goblins

import androidx.compose.ui.text.TextRange
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.chat.*
import io.github.hansffu.goblins.conversation.TerminalPage
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import kotlin.test.*

class ChatSessionTest {
    @Test fun pinnedChatSurvivesLossAndDiscardsOnlyOnLeave() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            withTimeout(10_000) {
                val server = FakeServer().apply { seedOverview(true, chat = true) }
                val store = ServerStore { listOf(ServerEntry("desk", "desk", "dev")) }
                val chat = MockChat()
                ConnectionManager(this, store, MemoryActions()) { MockTransport(server, chat) }.use { manager ->
                    val live = manager.connections.first { it["desk"] is Connection.Live }["desk"] as Connection.Live
                    val page = TerminalPage("desk", live.instance, "s4", live.connectionId, false, acp = true)
                    val id = ItemId(page.entry, page.goblin)
                    assertNull(manager.terminal(id, page.instance))
                    assertNull(manager.terminal(id, "different", acp = true))
                    assertNull(manager.terminal(id.copy(remote = "s2"), live.instance, acp = true))
                    val stale = ChatSession(manager, page.copy(connection = -1, takeover = true), false)
                    stale.foreground(true)
                    assertEquals(TerminalStatus.Lost, stale.status)
                    assertEquals(0, server.terminalAttachments)
                    stale.viewModelScope.cancel()
                    val session = ChatSession(manager, page, false)
                    suspend fun waitFor(condition: () -> Boolean) {
                        while (!condition()) delay(10)
                    }
                    try {
                        session.foreground(true)
                        waitFor { session.screen.enabled }
                        session.viewer!!.visible("work", true)
                        waitFor { session.screen.groups["work"]?.latest != null }
                        assertEquals(2, session.screen.groups["work"]?.latest?.blocks?.size)
                        session.edit("/re")
                        val suggestions = session.screen.suggestions(session.input)
                        assertEquals("review", suggestions.first().name)
                        session.complete(suggestions[1])
                        assertEquals("/refactor ", session.input)
                        assertEquals(TextRange(session.input.length), session.composer.selection)
                        assertTrue(session.screen.enabled)
                        assertTrue(session.screen.suggestions(session.input).isEmpty())
                        session.complete(suggestions.first())
                        assertEquals("/refactor ", session.input)
                        assertEquals(1, session.screen.agent!!.queue.size)
                        session.edit("more")
                        session.viewer!!.submit()
                        waitFor { session.screen.agent?.queue?.size == 2 }
                        assertEquals("", session.input)
                        session.edit("/disconnect")
                        session.viewer!!.submit()
                        waitFor { session.status == TerminalStatus.Lost }
                        assertFalse(session.screen.enabled)
                        assertEquals("/disconnect", session.input)
                        assertEquals(2, session.screen.agent!!.queue.size)
                        fun attached() = (manager.connections.value["desk"] as? Connection.Live)
                            ?.goblins?.single { it.id == id }?.terminalAttached
                        waitFor { attached() == false }
                        server.setTerminalAttached("s4", true)
                        waitFor { attached() == true }
                        session.retry()
                        waitFor { session.retryBusy }
                        session.resolveRetry(false)
                        assertEquals(TerminalStatus.Lost, session.status)
                        assertEquals("/disconnect", session.input)
                        assertEquals(2, session.screen.agent!!.queue.size)
                        assertTrue(attached() == true)
                        session.retry()
                        waitFor { session.retryBusy }
                        session.resolveRetry(true)
                        waitFor { session.screen.enabled }
                        assertEquals("/disconnect", session.input)
                        assertEquals(2, session.screen.agent!!.queue.size)
                        session.foreground(false)
                        assertEquals("", session.input)
                        session.foreground(true)
                        waitFor { session.screen.enabled }
                        assertEquals(2, session.screen.agent!!.queue.size)
                        session.detach()
                        assertEquals(TerminalStatus.Cancelled, session.status)
                    } finally {
                        session.viewModelScope.cancel()
                    }
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun onlyStaticShellSyntaxAndPinnedIdsReachSsh() {
        val attach = chatCommand("abc-s4", "abc")
        assertTrue("GOBLINS_NEW_TERMINAL=1 goblins attach abc-s4 --instance abc" in attach)
        assertFalse("--snapshot" in attach || "--size" in attach)
        assertTrue("exec --instance abc --session abc-s4 docs-writer -- " in imageCommand("abc-s4", "abc", "docs-writer"))
        for (argument in listOf("a;echo bad", "--help", "x\ny", "$(pwd)", "")) {
            assertFails { chatCommand(argument, "abc") }
            assertFails { imageCommand("s4", "abc", argument) }
        }
    }
}
