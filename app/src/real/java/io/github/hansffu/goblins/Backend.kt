package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.CoroutineScope

// No saved Hosts until spec 01 provides persistence and SSH.
internal fun createManager(scope: CoroutineScope) =
    ConnectionManager(scope, ServerStore { emptyList() }, MemoryActions()) { error("No SSH transport") }
