package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.CoroutineScope

internal fun createManager(scope: CoroutineScope): ConnectionManager {
    val hosts = mapOf("desk" to FakeServer(), "lab" to FakeServer())
    val entries = hosts.keys.map { ServerEntry(it, it) }
    return ConnectionManager(scope, ServerStore { entries }, MemoryActions()) { hosts.getValue(it.id).connect() }
}
