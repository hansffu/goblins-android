package io.github.hansffu.goblins

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.hosts.HostsStore
import kotlinx.coroutines.flow.*

internal class AppViewModel(val store: HostsStore) : ViewModel() {
    val overview = combine(store.hosts, store.manager.connections) { rows, _ ->
        rows?.let { store.manager.overview() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
}
