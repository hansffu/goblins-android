package io.github.hansffu.goblins.conversation

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.github.hansffu.goblins.domain.ItemId
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.instance
import io.github.hansffu.goblins.navigation.AppDestination
import io.github.hansffu.goblins.navigation.ClearVisibleWait
import io.github.hansffu.goblins.navigation.NotificationTarget
import io.github.hansffu.goblins.navigation.RunDestination
import io.github.hansffu.goblins.notifications.Notifications
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("io.github.hansffu.goblins.Profile")
internal data class Profile(val entry: String, val instance: String, val goblin: String) : RunDestination

@Serializable
@SerialName("io.github.hansffu.goblins.NewThread")
internal data class NewThread(val entry: String, val instance: String, val goblin: String, val denial: String? = null) : AppDestination

@Serializable
@SerialName("io.github.hansffu.goblins.ThreadPage")
internal data class ThreadPage(val entry: String, val instance: String, val goblin: String, val thread: String) : NotificationTarget, RunDestination

internal fun Profile.thread(id: String) = ThreadPage(entry, instance, goblin, id)
internal fun Profile.afterRun(confirmedThread: String?): RunDestination = confirmedThread?.let(::thread) ?: this

internal fun Overview.profile(id: ItemId) = Profile(id.entry, instance(id), id.remote)

internal fun NavGraphBuilder.conversationGraph(
    overview: () -> Overview,
    back: (NavBackStackEntry) -> Unit,
    chat: ConversationViewModel, notifications: Notifications,
    navigate: (AppDestination) -> Unit,
    created: (NavBackStackEntry, ThreadPage) -> Unit,
) {
    composable<Profile> { GoblinScreen(overview(), { back(it) }, it.toRoute(), chat, navigate, navigate, navigate, navigate) }
    composable<NewThread> { entry ->
        NewConversation(overview(), { back(entry) }, entry.toRoute(), chat) { created(entry, it) }
    }
    composable<ThreadPage> {
        val page = it.toRoute<ThreadPage>()
        ClearVisibleWait(it, page, overview(), notifications)
        ConversationScreen(overview(), { back(it) }, page, chat, navigate, notifications)
    }
}
