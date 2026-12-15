package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.raids.RaidViewModel
import io.github.hansffu.goblins.raids.page
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RaidViewModelTest {
    @Test fun feedbackAndPendingActionsStayWithTheOriginalPage() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val manager = ConnectionManager(backgroundScope, ServerStore { emptyList() }, MemoryActions()) { error("No Host") }
        try {
            val model = RaidViewModel(manager)
            val id = ItemId("desk", "r1")
            val target = Roster("i1", Raid(id, "release", false), 1uL, null, emptyList(), null)
            val page = target.page
            model.apply(target, RaidAction.Dissolve(false))
            assertTrue(page in model.uiState.value.busy)
            assertFalse(page.copy(entry = "other") in model.uiState.value.busy)
            testScheduler.runCurrent()
            assertFalse(page in model.uiState.value.busy)
            assertContains(model.uiState.value.feedback.getValue(page), "Nothing was sent")
            assertNull(model.uiState.value.feedback[page.copy(instance = "i2")])
            assertNull(model.uiState.value.feedback[page.copy(raid = "new")])
        } finally {
            manager.close()
            Dispatchers.resetMain()
        }
    }
}
