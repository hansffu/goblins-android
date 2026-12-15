package io.github.hansffu.goblins.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.instance
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal data class CardKey(val instance: String, val goblin: ItemId, val item: ItemId, val approval: String?)
internal fun Overview.keyOf(item: WaitingItem) =
    CardKey(instance(item.id), item.goblin.id, item.id, item.request?.approval)

internal data class Leaving(val item: WaitingItem, val note: String, val index: Int)

internal data class Pick(val message: ItemId, val body: String, val editing: Boolean = false)

internal data class InboxState(
    val confirmed: Map<CardKey, Boolean> = emptyMap(),
    val picks: Map<CardKey, Pick> = emptyMap(),
    val busy: Map<CardKey, String> = emptyMap(),
    val errors: Map<CardKey, String> = emptyMap(),
)

internal class InboxViewModel(private val manager: ConnectionManager) : ViewModel() {
    private val mutableState = MutableStateFlow(InboxState())
    val uiState = mutableState.asStateFlow()
    val unconfirmed = manager.unconfirmed

    fun markRead(instance: String, thread: Conversation) = manager.markRead(instance, thread)
    suspend fun commandResult(instance: String, request: HostRequest) = manager.commandResult(instance, request)

    fun pick(key: CardKey, value: Pick?) {
        mutableState.update { it.copy(picks = if (value == null) it.picks - key else it.picks + (key to value)) }
    }

    private fun itemLeft(key: CardKey) {
        mutableState.update {
            it.copy(picks = if (it.picks[key]?.editing == true) it.picks else it.picks - key, errors = it.errors - key)
        }
    }

    // A receipt can arrive before or after Compose observes the item leaving.
    // Match only this parent/approval and its specific result, once.
    private class Attempt(val parent: ItemId?, val decision: Boolean?) {
        val result = CompletableDeferred<Outcome>()
    }
    private val attempts = mutableMapOf<CardKey, Attempt>()

    private suspend fun handledHere(key: CardKey, item: WaitingItem, thread: Conversation?, request: HostRequest?): Boolean {
        val attempt = attempts[key] ?: return false
        if (attempt.parent != item.conversation?.latest?.id) return false
        val accepted = attempt.result.await() as? Outcome.Accepted ?: return false
        return if (attempt.decision != null) {
            request?.approved == attempt.decision && accepted.message == request.id
        } else {
            thread?.answered == true && thread.latest?.id == accepted.message &&
                thread.latest?.parent == attempt.parent?.remote
        }
    }

    suspend fun reconcile(previous: Overview, state: Overview, onLeaving: (CardKey, Leaving) -> Unit) {
        val current = state.waiting.associateBy { state.keyOf(it) }
        previous.waiting.forEachIndexed { index, item ->
            val key = previous.keyOf(item)
            val host = state.host(key.item.entry, key.instance) ?: return@forEachIndexed
            if (key in current) return@forEachIndexed
            if (item.conversation != null && (host.live?.mailbox != MailboxFreshness.CURRENT ||
                    previous.host(item.id).live?.mailbox != MailboxFreshness.CURRENT)) return@forEachIndexed
            val thread = host.conversations.find { it.id == item.id }
            val request = host.live?.requests?.find { it.id == item.id && it.approval == key.approval }
            if (handledHere(key, item, thread, request)) return@forEachIndexed
            val note = when {
                key.goblin !in host.goblins -> "Goblin stopped"
                item.conversation != null && thread?.answered == true -> "Already answered"
                item.conversation != null && thread == null -> "Conversation unavailable"
                item.conversation != null -> "No longer blocking"
                request?.approved != null -> if (request.approved == true) "Already decided · Approved" else "Already decided · Denied"
                request == null && host.live?.requests?.any { it.id == item.id } == true -> "Request changed"
                request?.state == "withdrawn" -> "Withdrawn"
                request?.state == "expired" -> "Expired"
                else -> "Request unavailable"
            }
            onLeaving(key, Leaving(item, note, index))
            itemLeft(key)
        }
        retainWaiting(current)
    }

    private fun retainWaiting(items: Map<CardKey, WaitingItem>) {
        attempts.entries.removeAll { (key, attempt) ->
            key !in items || items[key]?.conversation?.latest?.id != attempt.parent
        }
    }

    fun submit(key: CardKey, item: WaitingItem, body: String = "", approve: Boolean? = null, reviewed: Boolean = false) {
        if (uiState.value.busy.containsKey(key)) return
        mutableState.update { it.copy(busy = it.busy + (key to (if (approve == null) "Sending…" else if (approve) "Sending approval…" else "Sending denial…"))) }
        mutableState.update { it.copy(errors = it.errors - key) }
        val attempt = Attempt(item.conversation?.latest?.id, approve)
        attempts[key] = attempt
        viewModelScope.launch {
            try {
                val outcome = manager.act(key.instance, item, body, approve, reviewed)
                if (approve != null && outcome is Outcome.Accepted) mutableState.update { it.copy(confirmed = it.confirmed + (key to approve)) }
                attempt.result.complete(outcome)
                if (outcome !is Outcome.Accepted) attempts.remove(key)
                when (outcome) {
                    Outcome.Rejected, Outcome.DuplicateKey -> {
                        val error = when {
                            manager.overview().waiting.none { live ->
                                val request = item.request
                                if (request == null) live == item else live.request == request &&
                                    request.context(live.goblin) == request.context(item.goblin)
                            } -> "Item changed. Nothing sent."
                            approve == null -> "Not sent. Try again."
                            else -> "Decision not sent. Try again."
                        }
                        mutableState.update { it.copy(errors = it.errors + (key to error)) }
                    }
                    else -> mutableState.update { it.copy(picks = it.picks - key) }
                }
            } finally {
                attempt.result.complete(Outcome.Unconfirmed)
                mutableState.update { it.copy(busy = it.busy - key) }
            }
        }
    }
}
