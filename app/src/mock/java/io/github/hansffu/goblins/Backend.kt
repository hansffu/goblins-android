package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.CoroutineScope

internal fun createManager(scope: CoroutineScope): ConnectionManager {
    val hosts = mapOf("desk" to FakeServer().apply { seedOverview(true) },
        "lab" to FakeServer().apply { seedOverview(false) })
    val entries = listOf(ServerEntry("desk", "hansf-desktop"), ServerEntry("lab", "hetzner-1"),
        ServerEntry("build", "build-box"))
    return ConnectionManager(scope, ServerStore { entries }, MemoryActions()) {
        hosts[it.id]?.connect() ?: throw java.io.IOException("Offline")
    }
}
