package io.github.hansffu.goblins.hosts

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.navigation.AppDestination
import io.github.hansffu.goblins.navigation.NotificationTarget
import io.github.hansffu.goblins.ui.components.Page
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("io.github.hansffu.goblins.Hosts")
internal object Hosts : NotificationTarget

@Serializable
@SerialName("io.github.hansffu.goblins.AddHost")
internal object AddHost : AppDestination

@Serializable
@SerialName("io.github.hansffu.goblins.EditHost")
internal data class EditHost(val id: String) : AppDestination

internal fun NavGraphBuilder.hostsGraph(
    overview: () -> Overview,
    back: (NavBackStackEntry) -> Unit,
    store: HostsStore,
    navigate: (AppDestination) -> Unit,
    empty: () -> Unit,
) {
    composable<Hosts> { HostsScreen(overview(), { back(it) }, store, navigate, navigate, empty) }
    composable<AddHost> {
        HostEditor({ back(it) }, viewModel { HostFormViewModel(store, null) })
    }
    composable<EditHost> { entry ->
        val id = entry.toRoute<EditHost>().id
        val old = remember(id) { overview().hosts.find { it.entry.id == id }?.entry }
        if (old == null) Page({ back(entry) }, "Edit Host") { Text("Host removed.") }
        else HostEditor({ back(entry) }, viewModel { HostFormViewModel(store, old) })
    }
}
