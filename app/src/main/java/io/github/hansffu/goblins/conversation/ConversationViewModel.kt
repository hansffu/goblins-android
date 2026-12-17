package io.github.hansffu.goblins.conversation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.notifications.Notifications
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.persistence.Drafts
import io.github.hansffu.goblins.persistence.ShadeDraft
import io.github.hansffu.goblins.sync.ConnectionManager
import io.github.hansffu.goblins.ui.components.plain
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class ConversationState(
    val drafts: Map<ThreadPage, Draft> = emptyMap(),
    val sending: Map<ThreadPage, Draft> = emptyMap(),
    val notices: Map<Profile, String> = emptyMap(),
    val changing: Map<Profile, Boolean> = emptyMap(),
    val accepted: Map<ThreadPage, Delivery.Sent> = emptyMap(),
    val ready: Boolean,
) {
    fun draft(route: ThreadPage) = drafts[route] ?: Draft(route.entry, route.instance, route.goblin, route.thread)
}

internal class ConversationViewModel(private val manager: ConnectionManager, private val dao: Drafts? = null) : ViewModel() {
    private val mutableState = MutableStateFlow(ConversationState(ready = dao == null))
    val uiState = mutableState.asStateFlow()
    val unconfirmed = manager.unconfirmed

    private val lock = Mutex()
    private val expiration = mutableMapOf<Profile, Job>()

    init {
        if (dao != null) viewModelScope.launch {
            val saved = dao.all().associateBy { it.route }
            mutableState.update { it.copy(drafts = it.drafts + saved, ready = true) }
        }
    }

    fun draft(route: ThreadPage) = uiState.value.draft(route)
    fun markRead(instance: String, thread: Conversation) = manager.markRead(instance, thread)
    fun acknowledge(route: ThreadPage) {
        mutableState.update { it.copy(accepted = it.accepted - route) }
    }

    fun edit(value: Draft) {
        mutableState.update { it.copy(drafts = it.drafts + (value.route to value)) }
        if (dao != null && value.route !in uiState.value.sending) viewModelScope.launch {
            lock.withLock {
                if (uiState.value.drafts[value.route] != value || value.route in uiState.value.sending) return@withLock
                if (value.body.isEmpty() && value.parent == null && value.subject == null) dao.remove(value)
                else dao.save(value)
            }
        }
    }

    fun recover(expected: Draft, reply: ShadeDraft, seen: String?, notifications: Notifications) {
        val route = expected.route
        if (dao == null || ThreadPage(reply.entry, reply.instance, reply.goblin, reply.thread) != route) return
        viewModelScope.launch {
            lock.withLock {
                if (!uiState.value.ready || route in uiState.value.sending || draft(route) != expected) return@withLock
                val next = expected.copy(body = reply.body, parent = reply.parent,
                    seen = reply.parent ?: seen, failed = false, suggestion = false)
                // Reserve the composer before suspending. Edits and sends wait for
                // this write, and the recovered row stays until the draft is durable.
                mutableState.update { it.copy(drafts = it.drafts + (route to next)) }
                withContext(NonCancellable) {
                    if (expected.body.isNotEmpty() &&
                        (expected.body != next.body || expected.parent != next.parent)) {
                        notifications.keepExisting(expected)
                    }
                    dao.save(next)
                    notifications.consume(reply)
                }
            }
        }
    }

    fun clear(value: Draft) = edit(Draft(value.entry, value.instance, value.goblin, value.thread))

    fun submit(value: Draft, thread: Conversation?, guard: () -> Boolean = { true },
        unconfirmed: () -> Unit = {}, created: (String) -> Unit = {}) {
        val route = value.route
        if (!uiState.value.ready || route in uiState.value.sending || value.body.isBlank() ||
            value.seen != thread?.latest?.id?.remote || route.thread != thread?.id?.remote.orEmpty()) return
        if (value.suggestion && thread?.activeQuestion()?.id?.remote != value.parent) return
        mutableState.update { it.copy(sending = it.sending + (route to value)) }
        val target = Destination(route.instance, ItemId(route.entry, route.goblin), thread)
        viewModelScope.launch {
            try {
                // Finish any earlier draft write before the Room dispatch transaction consumes it.
                lock.withLock { }
                val result = manager.write(target, value.body, value.parent, value.title.takeIf { thread == null }, guard)
                mutableState.update { it.copy(sending = it.sending - route) }
                when (result) {
                    Delivery.Blocked -> {
                        edit(value.copy(failed = false, suggestion = false))
                        unconfirmed()
                    }
                    Delivery.NotSent -> edit(value.copy(failed = true))
                    Delivery.Unconfirmed -> {
                        clear(value)
                        unconfirmed()
                    }
                    is Delivery.Sent -> {
                        clear(value)
                        if (thread == null) created(result.conversation) else mutableState.update { it.copy(accepted = it.accepted + (route to result)) }
                    }
                }
            } finally {
                mutableState.update { it.copy(sending = it.sending - route) }
            }
        }
    }

    fun onTerminalExit(profile: Profile) {
        expiration.remove(profile)?.cancel()
        expiration[profile] = viewModelScope.launch {
            val id = ItemId(profile.entry, profile.goblin)
            withTimeoutOrNull(5000) {
                manager.connections.map { connections ->
                    val host = connections[profile.entry] as? Connection.Live
                    host?.takeIf { it.instance == profile.instance }?.goblins?.find { it.id == id }
                }.distinctUntilChanged().collect { row ->
                    if (row != null && !row.terminalAttached) {
                        val name = plain(row.agentName)
                        mutableState.update { it.copy(notices = it.notices + (profile to "Released. Open $name in Emacs.")) }
                    } else mutableState.update { it.copy(notices = it.notices - profile) }
                }
            }
            mutableState.update { it.copy(notices = it.notices - profile) }
            expiration.remove(profile)
        }
    }

    fun change(profile: Profile, thread: Conversation? = null) {
        if (profile in uiState.value.changing) return
        expiration.remove(profile)?.cancel()
        mutableState.update { it.copy(changing = it.changing + (profile to true)) }
        mutableState.update { it.copy(notices = it.notices - profile) }
        val target = Destination(profile.instance, ItemId(profile.entry, profile.goblin), thread)
        viewModelScope.launch {
            try {
                val result = if (thread == null) manager.stop(target) else manager.changeStatus(target)
                val notice = when (result) {
                    is Outcome.Accepted -> when (thread?.status) {
                        null -> "Stop requested"
                        "resolved" -> "Reopened"
                        else -> "Resolved"
                    }
                    Outcome.Unconfirmed -> "Unconfirmed · waiting for the Server"
                    else -> "Couldn’t apply the change. Check the current state."
                }
                mutableState.update { it.copy(notices = it.notices + (profile to notice)) }
                expiration[profile] = viewModelScope.launch {
                    delay(5000)
                    mutableState.update { it.copy(notices = it.notices - profile) }
                    expiration.remove(profile)
                }
            } finally {
                mutableState.update { it.copy(changing = it.changing - profile) }
            }
        }
    }
}
