package io.github.hansffu.goblins

import io.github.hansffu.goblins.conversation.ConversationViewModel
import io.github.hansffu.goblins.conversation.ThreadPage
import io.github.hansffu.goblins.conversation.answeredSinceEdit
import io.github.hansffu.goblins.conversation.title
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ConversationViewModelTest {
    @Test fun onlyAnAnswerToTheDraftQuestionAfterTheSeenMessageShowsTheNotice() {
        val question = Message(ItemId("desk", "m1"), "Which database?", false, question = true)
        val answer = Message(ItemId("desk", "m2"), "SQLite", true, parent = "m1")
        val thread = Conversation(ItemId("desk", "c1"), ItemId("desk", "s2"), "blocking",
            listOf(question, answer), "Database")
        val draft = Draft("desk", "i1", "s2", "c1", "Use Postgres", parent = "m1", seen = "m1")
        assertTrue(draft.answeredSinceEdit(thread))
        assertTrue(draft.copy(parent = null).answeredSinceEdit(thread))
        assertFalse(draft.copy(seen = "m2").answeredSinceEdit(thread))
        assertFalse(draft.copy(body = "").answeredSinceEdit(thread))
        assertFalse(draft.answeredSinceEdit(thread.copy(messages = listOf(question, answer.copy(parent = "other")))))
        assertFalse(draft.answeredSinceEdit(thread.copy(completeTail = false)))
    }

    @Test fun editsKeepIdentityAndSubject() = runTest {
        val manager = ConnectionManager(backgroundScope, ServerStore { emptyList() }, MemoryActions()) { error("No Host") }
        val model = ConversationViewModel(manager)
        val page = ThreadPage("desk", "i1", "s2", "t1")
        val draft = model.draft(page).copy(body = "Progress\nHow is it going?", parent = "m1", seen = "m1")
        assertEquals("Progress", draft.title)
        model.edit(draft.copy(subject = "Edited", body = "Next"))
        assertEquals("Edited", model.draft(page).title)
        assertEquals("", model.draft(page.copy(entry = "lab")).body)
        assertEquals("", model.draft(page.copy(instance = "i2")).body)
        assertEquals("", model.draft(page.copy(goblin = "s3")).body)
        assertEquals("", model.draft(page.copy(thread = "t2")).body)
        model.clear(draft)
        assertNull(model.draft(page).parent)
        manager.close()
    }
}
