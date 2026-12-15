package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*

internal fun Overview.host(entry: String, instance: String) =
    connected.singleOrNull { it.entry.id == entry && it.live?.instance == instance }

internal fun Overview.host(id: ItemId) = connected.single { it.entry.id == id.entry }
internal fun Overview.instance(id: ItemId) = checkNotNull(host(id).live).instance
