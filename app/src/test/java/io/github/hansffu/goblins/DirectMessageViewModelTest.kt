package io.github.hansffu.goblins

import io.github.hansffu.goblins.conversation.ConversationViewModel
import io.github.hansffu.goblins.conversation.DirectSheet
import io.github.hansffu.goblins.conversation.Profile
import io.github.hansffu.goblins.conversation.thread
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DirectMessageViewModelTest {
    private val fake = FakeServer { 2_000_000uL }.apply { seedOverview(true) }

    private suspend fun TestScope.withModel(block: suspend (ConnectionManager, ConversationViewModel) -> Unit) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val manager = ConnectionManager(backgroundScope, ServerStore { listOf(ServerEntry("d", "desktop", "dev")) },
            MemoryActions()) { fake.connect() }
        val model = ConversationViewModel(manager)
        try {
            testScheduler.runCurrent()
            block(manager, model)
        } finally {
            manager.close()
            Dispatchers.resetMain()
        }
    }

    @Test fun refusedDirectMessageKeepsTheTextAndNeverTurnsIntoAnInboxRetry() = runTest {
        withModel { manager, model ->
            val profile = Profile("d", "i1", "s2")
            val thread = manager.overview().conversations.first { it.goblin == ItemId("d", "s2") }
            val page = profile.thread(thread.id.remote)
            fake.directRefusal = "the chat has an unfinished draft"
            val draft = model.draft(page).copy(body = "/review", seen = thread.latest?.id?.remote)
            model.edit(draft)
            model.submit(draft, thread, direct = true)
            assertTrue(page in model.uiState.value.direct)
            model.uiState.first { page !in it.sending && page in it.refused }
            assertEquals("/review", model.draft(page).body)
            assertFalse(model.draft(page).failed)
            assertEquals("the chat has an unfinished draft", model.uiState.value.refused[page])
            model.edit(model.draft(page).copy(body = "/review now"))
            assertNull(model.uiState.value.refused[page])
            assertEquals(1, fake.directSends)
        }
    }

    @Test fun goblinScreenSheetSendsAResolvedConversation() = runTest {
        withModel { manager, model ->
            val profile = Profile("d", "i1", "s2")
            model.sendDirect(profile, "/review")
            assertIs<DirectSheet.Sending>(model.uiState.value.sheets[profile])
            model.uiState.first { it.sheets[profile] !is DirectSheet.Sending }
            testScheduler.runCurrent()
            assertEquals(DirectSheet.Taken, model.uiState.value.sheets[profile])
            val created = manager.overview().conversations.single { it.subject == "/review" }
            assertEquals("resolved", created.status)
            assertTrue(created.messages.single().direct)
            model.closeSheet(profile)
            assertNull(model.uiState.value.sheets[profile])
        }
    }

    @Test fun lateRefusalGivesTheTextBackInTheSheet() = runTest {
        withModel { manager, model ->
            val profile = Profile("d", "i1", "s2")
            fake.directUnconfirmed = true
            model.sendDirect(profile, "/review")
            model.uiState.first { it.sheets[profile] == DirectSheet.Unconfirmed }
            val pending = manager.unconfirmed.value.values.single()
            fake.directRefusal = "the chat has an unfinished draft"
            model.checkDirect(pending)
            val sheet = model.uiState.first { it.sheets[profile] is DirectSheet.Refused }.sheets[profile]
            assertEquals(DirectSheet.Refused("/review", "the chat has an unfinished draft"), sheet)
            assertTrue(manager.unconfirmed.value.isEmpty())
        }
    }
}
