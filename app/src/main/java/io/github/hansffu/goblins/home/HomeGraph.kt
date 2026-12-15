package io.github.hansffu.goblins.home

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import io.github.hansffu.goblins.conversation.Profile
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.hosts.AddHost
import io.github.hansffu.goblins.hosts.Hosts
import io.github.hansffu.goblins.navigation.AppDestination
import io.github.hansffu.goblins.raids.RaidPage
import io.github.hansffu.goblins.setup.Projects
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("io.github.hansffu.goblins.Search")
internal object Search : AppDestination

internal fun NavGraphBuilder.homeGraph(
    overview: () -> Overview,
    back: (NavBackStackEntry) -> Unit,
    navigate: (AppDestination) -> Unit,
) {
    composable<Search> { SearchScreen(overview(), { back(it) }, navigate, navigate, navigate) }
}

internal class HomeLinks(
    val onHosts: (Hosts) -> Unit,
    val onProjects: (Projects) -> Unit,
    val onSearch: (Search) -> Unit,
    val onRaidPage: (RaidPage) -> Unit,
    val onProfile: (Profile) -> Unit,
    val onAddHost: (AddHost) -> Unit,
) {
    constructor(navigate: (AppDestination) -> Unit) : this(navigate, navigate, navigate, navigate, navigate, navigate)
}
