package io.github.hansffu.goblins.setup

import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.github.hansffu.goblins.conversation.ConversationViewModel
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.hosts.HostsStore
import io.github.hansffu.goblins.navigation.AppDestination
import io.github.hansffu.goblins.navigation.RunDestination
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("io.github.hansffu.goblins.Projects")
internal data class Projects(val entry: String? = null, val instance: String? = null, val raid: String? = null) : AppDestination

@Serializable
@SerialName("io.github.hansffu.goblins.Setup")
internal data class Setup(val entry: String, val instance: String, val project: String, val raid: String? = null) : AppDestination

internal fun NavGraphBuilder.setupGraph(
    overview: () -> Overview,
    back: (NavBackStackEntry) -> Unit,
    store: HostsStore, chat: ConversationViewModel,
    navigate: (AppDestination) -> Unit,
    finish: (NavBackStackEntry, RunDestination) -> Unit,
) {
    composable<Projects> {
        val context = androidx.compose.ui.platform.LocalContext.current
        ProjectScreen(overview(), { back(it) }, it.toRoute(), viewModel { ProjectsViewModel(context, store.manager) }, navigate)
    }
    composable<Setup> { entry ->
        SetupScreen(overview(), { back(entry) }, entry.toRoute(), viewModel { SetupViewModel(store.manager) }, chat, navigate) { finish(entry, it) }
    }
}
