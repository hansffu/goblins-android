package io.github.hansffu.goblins.conversation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.notifications.Notifications
import io.github.hansffu.goblins.protocol.SessionTerminal
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.persistence.Drafts
import io.github.hansffu.goblins.persistence.ShadeDraft
import io.github.hansffu.goblins.sync.ConnectionManager
import io.github.hansffu.goblins.ui.components.plain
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
    /** Routes whose message in flight is a direct one. */
    val direct: Set<ThreadPage> = emptySet(),
    /** Why the last direct message wasn't delivered. The draft keeps its text. */
    val refused: Map<ThreadPage, String> = emptyMap(),
    val checking: Set<ItemId> = emptySet(),
    val sheets: Map<Profile, DirectSheet> = emptyMap(),
) {
    fun draft(route: ThreadPage) = drafts[route] ?: Draft(route.entry, route.instance, route.goblin, route.thread)
}

internal sealed interface DirectSheet {
    data class Sending(val body: String) : DirectSheet
    data class Refused(val body: String, val reason: String) : DirectSheet
    data object Taken : DirectSheet
    data object Unconfirmed : DirectSheet
}

internal fun refusal(result: Delivery) = when (result) {
    is Delivery.Refused -> result.reason.ifBlank { "The Goblin didn't take it." }
    else -> "Couldn't send it. Check the connection and try again."
}

internal class ConversationViewModel(private val manager: ConnectionManager, private val dao: Drafts? = null) : ViewModel() {
    private val mutableState = MutableStateFlow(ConversationState(ready = dao == null))
    val uiState = mutableState.asStateFlow()
    val unconfirmed = manager.unconfirmed

    // Navigation can save its arguments. Pass a single-use token, keeping the
    // actual selection in memory until the destination takes ownership.
    private var selection: Pair<TerminalPage, SessionTerminal>? = null

    fun select(page: TerminalPage, terminal: SessionTerminal): TerminalPage {
        val request = page.copy(selection = java.util.UUID.randomUUID().toString())
        selection = request to terminal
        return request
    }

    fun consume(page: TerminalPage): SessionTerminal? =
        selection?.takeIf { it.first == page }?.second?.also { selection = null }

    fun terminals(route: Profile, connection: Long) =
        manager.sharedTerminals(ItemId(route.entry, route.goblin), route.instance, connection)

    fun refreshTerminals(route: Profile, connection: Long) {
        if (terminals(route, connection) != null) manager.reconnect(route.entry)
    }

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
        mutableState.update {
            val refused = if (it.drafts[value.route]?.body != value.body) it.refused - value.route else it.refused
            it.copy(drafts = it.drafts + (value.route to value), refused = refused)
        }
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
        unconfirmed: () -> Unit = {}, direct: Boolean = false, created: (String) -> Unit = {}) {
        val route = value.route
        if (!uiState.value.ready || route in uiState.value.sending || value.body.isBlank() ||
            value.seen != thread?.latest?.id?.remote || route.thread != thread?.id?.remote.orEmpty()) return
        if (value.suggestion && thread?.activeQuestion()?.id?.remote != value.parent) return
        mutableState.update {
            it.copy(sending = it.sending + (route to value), refused = it.refused - route,
                direct = if (direct) it.direct + route else it.direct - route)
        }
        val target = Destination(route.instance, ItemId(route.entry, route.goblin), thread)
        viewModelScope.launch {
            try {
                // Finish any earlier draft write before the Room dispatch transaction consumes it.
                lock.withLock { }
                // A direct message answers nothing in the inbox, so it replies to no message.
                val result = manager.write(target, value.body, value.parent.takeUnless { direct },
                    value.title.takeIf { thread == null }, guard, direct = direct)
                mutableState.update { it.copy(sending = it.sending - route) }
                // A direct message that didn't go out keeps its text in the composer, never a Retry to the inbox.
                if (direct && (result is Delivery.Refused || result == Delivery.NotSent)) {
                    edit(value.copy(failed = false, suggestion = false))
                    mutableState.update { it.copy(refused = it.refused + (route to refusal(result))) }
                    return@launch
                }
                when (result) {
                    Delivery.Blocked -> {
                        edit(value.copy(failed = false, suggestion = false))
                        unconfirmed()
                    }
                    Delivery.NotSent, is Delivery.Refused -> edit(value.copy(failed = true))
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
                mutableState.update { it.copy(sending = it.sending - route, direct = it.direct - route) }
            }
        }
    }

    fun dismissRefusal(route: ThreadPage) = mutableState.update { it.copy(refused = it.refused - route) }

    /** Ask the Server again about an unconfirmed direct message, with its own key. */
    fun checkDirect(send: Send) {
        if (send.operation in uiState.value.checking) return
        mutableState.update { it.copy(checking = it.checking + send.operation) }
        viewModelScope.launch {
            try {
                val result = manager.checkDirect(send)
                val instance = send.instance ?: return@launch
                val profile = Profile(send.goblin.entry, instance, send.goblin.remote)
                val route = send.target?.let(profile::thread)
                when {
                    // A late refusal: nothing was submitted. Give the text back with the reason.
                    result is Delivery.Refused && route == null -> mutableState.update {
                        it.copy(sheets = it.sheets + (profile to DirectSheet.Refused(send.body, result.reason)))
                    }
                    result is Delivery.Refused && route != null -> {
                        val draft = draft(route)
                        if (draft.body.isBlank()) edit(draft.copy(body = send.body, failed = false))
                        mutableState.update { it.copy(refused = it.refused + (route to result.reason)) }
                    }
                    result is Delivery.Sent && route == null -> mutableState.update {
                        if (profile in it.sheets) it.copy(sheets = it.sheets + (profile to DirectSheet.Taken)) else it
                    }
                }
            } finally {
                mutableState.update { it.copy(checking = it.checking - send.operation) }
            }
        }
    }

    fun dismissDirect(send: Send) = manager.dismissDirect(send)

    /** The Goblin screen's Direct sheet. It sends without opening a conversation. */
    fun sendDirect(profile: Profile, body: String) {
        if (uiState.value.sheets[profile] is DirectSheet.Sending || body.isBlank()) return
        mutableState.update { it.copy(sheets = it.sheets + (profile to DirectSheet.Sending(body))) }
        viewModelScope.launch {
            val target = Destination(profile.instance, ItemId(profile.entry, profile.goblin))
            val subject = plain(body.lineSequence().first()).take(100)
            val next = when (val result = manager.write(target, body, subject = subject, direct = true, resolved = true)) {
                is Delivery.Sent -> DirectSheet.Taken
                Delivery.Unconfirmed -> DirectSheet.Unconfirmed
                Delivery.Blocked -> DirectSheet.Refused(body,
                    "An earlier direct message with this text is still unconfirmed. It wasn't sent again.")
                else -> DirectSheet.Refused(body, refusal(result))
            }
            mutableState.update { it.copy(sheets = it.sheets + (profile to next)) }
        }
    }

    fun closeSheet(profile: Profile) {
        if (uiState.value.sheets[profile] !is DirectSheet.Sending) mutableState.update { it.copy(sheets = it.sheets - profile) }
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
