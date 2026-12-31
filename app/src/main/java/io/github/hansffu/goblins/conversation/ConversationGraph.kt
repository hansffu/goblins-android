package io.github.hansffu.goblins.conversation

import android.app.AlarmManager
import android.os.PowerManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.github.hansffu.goblins.GoblinsApplication
import io.github.hansffu.goblins.chat.ChatSession
import io.github.hansffu.goblins.chat.ChatScreen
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
internal data class TerminalPage(
    val entry: String, val instance: String, val goblin: String, val connection: Long, val takeover: Boolean,
    val selection: String? = null, val acp: Boolean = false,
) : AppDestination

internal fun Profile.thread(id: String) = ThreadPage(entry, instance, goblin, id)
internal fun Profile.afterRun(confirmedThread: String?): RunDestination = confirmedThread?.let(::thread) ?: this

internal fun Overview.profile(id: ItemId) = Profile(id.entry, instance(id), id.remote)

internal fun NavGraphBuilder.conversationGraph(
    overview: () -> Overview,
    back: (NavBackStackEntry) -> Unit,
    chat: ConversationViewModel, manager: ConnectionManager, notifications: Notifications,
    navigate: (AppDestination) -> Unit,
    terminalParent: () -> NavBackStackEntry?,
    created: (NavBackStackEntry, ThreadPage) -> Unit,
) {
    composable<Profile> { entry ->
        val result = entry.savedStateHandle
        val busy by result.getStateFlow<Long?>("terminalBusy", null).collectAsStateWithLifecycle()
        val notice by result.getStateFlow<String?>("terminalNotice", null).collectAsStateWithLifecycle()
        val route = entry.toRoute<Profile>()
        val instance = overview().connected.singleOrNull { it.entry.id == route.entry }?.live?.instance
        val lifecycle by entry.lifecycle.currentStateAsState()
        LaunchedEffect(instance, lifecycle) {
            if (lifecycle == Lifecycle.State.RESUMED && instance != null && instance != route.instance) back(entry)
        }
        GoblinScreen(overview(), { back(entry) }, route, chat, navigate, navigate, navigate, navigate, navigate,
            busy, notice) {
            result["terminalBusy"] = null
            result["terminalNotice"] = null
        }
    }
    composable<TerminalPage> { entry ->
        val page = entry.toRoute<TerminalPage>()
        val id = ItemId(page.entry, page.goblin)
        val host = overview().host(page.entry, page.instance)
        val goblin = host?.identity(id)
        if (page.acp && page.selection == null) {
            val app = LocalContext.current.applicationContext as GoblinsApplication
            val session = viewModel {
                ChatSession(manager, page, entry.savedStateHandle.contains("opened"),
                    app.getSystemService(AlarmManager::class.java), app.store.background.lifetime)
            }
            SideEffect { entry.savedStateHandle["opened"] = true }
            val owner = LocalActivity.current
            LifecycleStartEffect(session) {
                session.foreground(true)
                onStopOrDispose {
                    if (owner?.isChangingConfigurations != true) {
                        session.foreground(false, screenOff = !app.getSystemService(PowerManager::class.java).isInteractive)
                    }
                }
            }
            val lifecycle by entry.lifecycle.currentStateAsState()
            val status = session.status
            val name = plain(goblin?.agentName ?: page.goblin)
            LaunchedEffect(status, lifecycle) {
                if (lifecycle != Lifecycle.State.RESUMED) return@LaunchedEffect
                val parent = terminalParent()?.savedStateHandle
                when (status) {
                    TerminalStatus.Busy -> parent?.set("terminalBusy", session.connection)
                    TerminalStatus.Taken, TerminalStatus.TakenWhileAway -> {
                        val away = if (status == TerminalStatus.TakenWhileAway) " while you were away" else ""
                        parent?.set("terminalNotice", "$name's Chat was opened somewhere else$away.")
                    }
                    TerminalStatus.Cancelled -> Unit
                    else -> return@LaunchedEffect
                }
                back(entry)
            }
            ChatScreen(name, plain(host?.entry?.label ?: page.entry), session)
            return@composable
        }
        val session = viewModel {
            // A restored back stack must not automatically reclaim a terminal.
            val shared = chat.consume(page)
            val restored = entry.savedStateHandle.contains("opened") || page.selection != null && shared == null
            TerminalSession(manager, id, page.instance, restored, page.connection, page.takeover, shared).also {
                if (page.selection != null && shared == null) it.detach()
            }
        }
        SideEffect { entry.savedStateHandle["opened"] = true }
        val owner = LocalActivity.current
        LifecycleStartEffect(session) {
            session.foreground(true)
            onStopOrDispose {
                if (owner?.isChangingConfigurations != true) session.foreground(false)
            }
        }
        val lifecycle by entry.lifecycle.currentStateAsState()
        val status by session.status.collectAsStateWithLifecycle()
        // Back is accepted only once the incoming navigation transition finishes.
        LaunchedEffect(status, lifecycle) {
            if (lifecycle != Lifecycle.State.RESUMED) return@LaunchedEffect
            val parent = terminalParent()?.savedStateHandle
            if (page.selection != null) {
                if (status in listOf(TerminalStatus.Cancelled, TerminalStatus.Restarted, TerminalStatus.Stopped))
                    back(entry)
                return@LaunchedEffect
            }
            when (status) {
                TerminalStatus.Busy -> parent?.set("terminalBusy", session.connectionId)
                TerminalStatus.Taken, TerminalStatus.TakenWhileAway -> {
                    val away = if (status == TerminalStatus.TakenWhileAway) " while you were away" else ""
                    parent?.set("terminalNotice", "${plain(goblin?.agentName ?: page.goblin)}'s Terminal was opened somewhere else$away.")
                }
                TerminalStatus.Cancelled -> Unit
                else -> return@LaunchedEffect
            }
            back(entry)
        }
        val activity = when (goblin?.activity) {
            Activity.WAITING -> "waiting for input"
            Activity.WORKING -> "working"
            Activity.IDLE -> "idle"
            else -> ""
        }
        TerminalScreen(plain(goblin?.agentName ?: page.goblin), plain(host?.entry?.label ?: page.entry),
            activity, goblin?.exitCode, session, session::detach)
    }
    composable<NewThread> { entry ->
        NewConversation(overview(), { back(entry) }, entry.toRoute(), chat) { created(entry, it) }
    }
    composable<ThreadPage> {
        val page = it.toRoute<ThreadPage>()
        ClearVisibleWait(it, page, overview(), notifications)
        ConversationScreen(overview(), { back(it) }, page, chat, navigate, notifications, onTerminal = navigate)
    }
}
