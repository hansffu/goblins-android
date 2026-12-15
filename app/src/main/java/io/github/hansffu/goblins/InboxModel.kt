package io.github.hansffu.goblins

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

internal data class CardKey(val instance: String, val goblin: ItemId, val item: ItemId, val approval: String?)
internal fun Overview.keyOf(item: WaitingItem) =
    CardKey(instance(item.id), item.goblin.id, item.id, item.request?.approval)

internal data class Pick(val message: ItemId, val body: String, val editing: Boolean = false)

internal class InboxModel(val manager: ConnectionManager) : ViewModel() {
    val confirmed = mutableStateMapOf<CardKey, Boolean>()
    val picks = mutableStateMapOf<CardKey, Pick>()
    val busy = mutableStateMapOf<CardKey, String>()
    val errors = mutableStateMapOf<CardKey, String>()

    // A receipt can arrive before or after Compose observes the item leaving.
    // Match only this parent/approval and its specific result, once.
    private class Attempt(val parent: ItemId?, val decision: Boolean?) {
        val result = CompletableDeferred<Outcome>()
    }
    private val attempts = mutableMapOf<CardKey, Attempt>()

    suspend fun handledHere(key: CardKey, item: WaitingItem, thread: Conversation?, request: HostRequest?): Boolean {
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

    fun retainWaiting(items: Map<CardKey, WaitingItem>) {
        attempts.entries.removeAll { (key, attempt) ->
            key !in items || items[key]?.conversation?.latest?.id != attempt.parent
        }
    }

    fun submit(key: CardKey, item: WaitingItem, body: String = "", approve: Boolean? = null, reviewed: Boolean = false) {
        if (busy.containsKey(key)) return
        busy[key] = if (approve == null) "Sending…" else if (approve) "Sending approval…" else "Sending denial…"
        errors.remove(key)
        val attempt = Attempt(item.conversation?.latest?.id, approve)
        attempts[key] = attempt
        viewModelScope.launch {
            try {
                val outcome = manager.act(key.instance, item, body, approve, reviewed)
                if (approve != null && outcome is Outcome.Accepted) confirmed[key] = approve
                attempt.result.complete(outcome)
                if (outcome !is Outcome.Accepted) attempts.remove(key)
                when (outcome) {
                    Outcome.Rejected, Outcome.DuplicateKey -> {
                        errors[key] = when {
                            manager.overview().waiting.none { live ->
                                val request = item.request
                                if (request == null) live == item else live.request == request &&
                                    request.context(live.goblin) == request.context(item.goblin)
                            } -> "Item changed. Nothing sent."
                            approve == null -> "Not sent. Try again."
                            else -> "Decision not sent. Try again."
                        }
                    }
                    else -> picks.remove(key)
                }
            } finally {
                attempt.result.complete(Outcome.Unconfirmed)
                busy.remove(key)
            }
        }
    }
}
