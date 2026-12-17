package io.github.hansffu.goblins.conversation

import androidx.compose.runtime.*
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.github.hansffu.goblins.TerminalScreen
import io.github.hansffu.goblins.TerminalSession
import io.github.hansffu.goblins.TerminalStatus
import io.github.hansffu.goblins.domain.Activity
import io.github.hansffu.goblins.domain.ItemId
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.instance
import io.github.hansffu.goblins.navigation.AppDestination
import io.github.hansffu.goblins.navigation.ClearVisibleWait
import io.github.hansffu.goblins.navigation.NotificationTarget
import io.github.hansffu.goblins.navigation.RunDestination
import io.github.hansffu.goblins.notifications.Notifications
import io.github.hansffu.goblins.sync.ConnectionManager
import io.github.hansffu.goblins.ui.components.plain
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

@Serializable
internal data class TerminalPage(val entry: String, val instance: String, val goblin: String) : AppDestination

internal fun Profile.thread(id: String) = ThreadPage(entry, instance, goblin, id)
internal fun Profile.afterRun(confirmedThread: String?): RunDestination = confirmedThread?.let(::thread) ?: this

internal fun Overview.profile(id: ItemId) = Profile(id.entry, instance(id), id.remote)

internal fun NavGraphBuilder.conversationGraph(
    overview: () -> Overview,
    back: (NavBackStackEntry) -> Unit,
    chat: ConversationViewModel, manager: ConnectionManager, notifications: Notifications,
    navigate: (AppDestination) -> Unit,
    created: (NavBackStackEntry, ThreadPage) -> Unit,
) {
    composable<Profile> {
        GoblinScreen(overview(), { back(it) }, it.toRoute(), chat, navigate, navigate, navigate, navigate, navigate)
    }
    composable<TerminalPage> { entry ->
        val page = entry.toRoute<TerminalPage>()
        val id = ItemId(page.entry, page.goblin)
        val host = overview().host(page.entry, page.instance)
        val goblin = host?.identity(id)
        val session = viewModel {
            // A restored back stack must not automatically reclaim a terminal.
            TerminalSession(manager, id, page.instance, entry.savedStateHandle.contains("opened"))
        }
        SideEffect { entry.savedStateHandle["opened"] = true }
        LifecycleStartEffect(session) {
            session.foreground(true)
            onStopOrDispose { session.foreground(false) }
        }
        val leave = {
            if (session.status.value == TerminalStatus.Live && goblin?.terminalAttached == true)
                chat.onTerminalExit(Profile(page.entry, page.instance, page.goblin))
            session.detach()
            back(entry)
        }
        val activity = when (goblin?.activity) {
            Activity.WAITING -> "Waiting for input"
            Activity.WORKING -> "Working"
            Activity.IDLE -> "Idle"
            else -> ""
        }
        TerminalScreen(plain(goblin?.agentName ?: page.goblin), plain(host?.entry?.label ?: page.entry),
            activity, goblin?.exitCode, session, leave)
    }
    composable<NewThread> { entry ->
        NewConversation(overview(), { back(entry) }, entry.toRoute(), chat) { created(entry, it) }
    }
    composable<ThreadPage> {
        val page = it.toRoute<ThreadPage>()
        ClearVisibleWait(it, page, overview(), notifications)
        ConversationScreen(overview(), { back(it) }, page, chat, navigate, notifications)
    }
}
