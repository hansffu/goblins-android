package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class BackendTest {
    @Test fun overviewUsesBothSubscriptionsAndExcludesOfflineHost() = runTest {
        val backend = Backend()
        io.github.hansffu.goblins.sync.ConnectionManager(backgroundScope,
            ServerStore { backend.seed.map { it.entry() } }, MemoryActions(), open = backend::open).use { manager ->
            testScheduler.runCurrent()
            val state = Overview(manager.entries, manager.connections.value)
            assertEquals(2, state.connected.size)
            assertEquals(1, state.attention)
            assertEquals(5, state.waiting.size)
            assertEquals(2, state.goblins.filter { it.agentName == "lead" }.map { it.id }.distinct().size)
            assertEquals(Activity.UNKNOWN, state.goblins.single { it.configuration == "review-bot" }.activity)
            assertNull(state.goblins.single { it.configuration == "shell" }.activity)
        }
    }
}
