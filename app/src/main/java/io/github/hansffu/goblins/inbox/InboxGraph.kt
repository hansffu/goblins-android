package io.github.hansffu.goblins.inbox

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.github.hansffu.goblins.conversation.ThreadPage
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.hosts.AddHost
import io.github.hansffu.goblins.hosts.Hosts
import io.github.hansffu.goblins.navigation.AppDestination
import io.github.hansffu.goblins.navigation.ClearVisibleWait
import io.github.hansffu.goblins.navigation.NotificationTarget
import io.github.hansffu.goblins.notifications.Notifications
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("io.github.hansffu.goblins.Review")
internal data class Review(val entry: String, val instance: String, val goblin: String, val request: String, val approval: String? = null, val history: Boolean = false) : NotificationTarget

internal fun NavGraphBuilder.inboxGraph(
    overview: () -> Overview,
    back: (NavBackStackEntry) -> Unit,
    queue: InboxViewModel, notifications: Notifications,
    navigate: (AppDestination) -> Unit,
) {
    composable<Review> {
        val page = it.toRoute<Review>()
        if (!page.history) ClearVisibleWait(it, page, overview(), notifications)
        RequestScreen(overview(), { back(it) }, page, queue, navigate)
    }
}

internal class InboxLinks(
    val onAddHost: (AddHost) -> Unit,
    val onHosts: (Hosts) -> Unit,
    val onThreadPage: (ThreadPage) -> Unit,
    val onReview: (Review) -> Unit,
) {
    constructor(navigate: (AppDestination) -> Unit) : this(navigate, navigate, navigate, navigate)
}
