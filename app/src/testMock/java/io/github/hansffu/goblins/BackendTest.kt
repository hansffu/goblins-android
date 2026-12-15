package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.Connection
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class BackendTest {
    @Test fun startupSubscribesToBothMockHosts() = runTest {
        createManager(backgroundScope).use { manager ->
            testScheduler.runCurrent()
            assertEquals(setOf("desk", "lab"), manager.connections.value.keys)
            for ((entry, state) in manager.connections.value) {
                val goblin = assertIs<Connection.Live>(state).goblins.single()
                assertEquals(entry, goblin.id.entry)
            }
        }
    }
}
