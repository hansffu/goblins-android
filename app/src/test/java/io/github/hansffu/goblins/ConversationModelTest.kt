package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ConversationModelTest {
    @Test fun editsKeepIdentityAndSubject() = runTest {
        val manager = ConnectionManager(backgroundScope, ServerStore { emptyList() }, MemoryActions()) { error("No Host") }
        val model = ConversationModel(manager)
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
