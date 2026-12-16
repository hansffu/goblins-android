package io.github.hansffu.goblins.hosts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.persistence.SavedHost
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal data class FormState(
    val entry: ServerEntry,
    val result: Connection? = null,
    val message: String? = null,
    val publicKey: String? = null,
    val keyError: String? = null,
    val saving: Boolean = false,
    val done: Boolean = false,
) {
    val ready get() = entry.valid && (entry.keyAlias == null || publicKey != null) &&
        result !is Connection.Connecting && !saving
}

internal class HostFormViewModel(private val store: HostsStore, val old: ServerEntry?) : ViewModel() {
    val tailnet = store.backend.tailnet
    private val id = UUID.randomUUID().toString()
    private val alias = "goblins-phone-$id"
    private val form = MutableStateFlow(FormState(old ?: ServerEntry(id, "", "", embedded = tailnet.state.value.connected)))
    val state = form.asStateFlow()
    private var alternateAddress = ""
    private var test: Job? = null
    private var generation: Job? = null

    init {
        old?.keyAlias?.let(::loadKey)
        viewModelScope.launch {
            tailnet.state.map { it.connected }.distinctUntilChanged().collect { connected ->
                val entry = form.value.entry
                if (!connected && entry.embedded) edit(entry)
                if (connected && old == null && entry.label.isEmpty() && !entry.embedded)
                    switchRoute(embedded = true)
            }
        }
    }

    private fun loadKey(key: String) {
        generation?.cancel()
        generation = viewModelScope.launch {
            try {
                val public = store.publicKey(key, create = key == alias)
                form.update { it.copy(publicKey = public) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                form.update { it.copy(keyError = if (key == alias)
                    "Couldn’t create the phone key. Switch sign-in methods and try again."
                else "Saved key unavailable. Revoke it on the Host, then remove and add this Host again.") }
            }
        }
    }

    fun switchRoute(embedded: Boolean) {
        val entry = form.value.entry
        if (entry.embedded == embedded) return
        edit(entry.copy(embedded = embedded, label = alternateAddress))
        alternateAddress = entry.label
    }

    fun edit(next: ServerEntry) {
        val current = form.value
        if (current.saving || current.done) return
        test?.cancel()
        val keyChanged = next.keyAlias != current.entry.keyAlias
        val sameHost = next.label == current.entry.label && next.embedded == current.entry.embedded
        val pin = old?.fingerprint ?: current.entry.fingerprint.takeIf { sameHost }.orEmpty()
        form.value = FormState(next.copy(fingerprint = pin, algorithm = next.algorithm.takeIf { pin.isNotEmpty() }),
            publicKey = current.publicKey.takeUnless { keyChanged }, keyError = current.keyError.takeUnless { keyChanged })
        if (keyChanged) {
            generation?.cancel()
            next.keyAlias?.let(::loadKey)
        }
    }

    fun signIn(key: Boolean) {
        edit(form.value.entry.copy(keyAlias = if (key) old?.keyAlias ?: alias else null))
    }

    private fun duplicate(entry: ServerEntry) =
        store.hosts.value.orEmpty().map { it.entry() }.duplicate(entry)

    fun check(verified: Boolean = false) {
        val current = form.value
        if (!current.ready) return
        val entry = if (verified) {
            val pin = current.result as? Connection.Verify ?: return
            current.entry.copy(fingerprint = pin.fingerprint, algorithm = pin.algorithm)
        } else current.entry
        val existing = duplicate(entry)
        if (existing != null) {
            form.value = current.copy(message = "Already saved as ${existing.account}.", result = null)
            return
        }
        form.value = current.copy(entry = entry, result = Connection.Connecting(), message = null)
        test = viewModelScope.launch {
            val timer = launch {
                delay(30_000)
                form.update { it.copy(result = Connection.Connecting(true)) }
            }
            val result = try {
                store.test(entry)
            } finally {
                timer.cancel()
            }
            ensureActive()
            val same = (result as? Connection.Verify)?.let { duplicate(entry.copy(fingerprint = it.fingerprint)) }
            form.update {
                if (same == null) it.copy(result = result)
                else it.copy(message = "Already saved as ${same.account}.", result = null)
            }
        }
    }

    fun save() {
        val current = form.value
        val live = current.result as? Connection.Live ?: return
        if (current.saving || current.done || current.entry.fingerprint.isBlank()) return
        form.value = current.copy(saving = true)
        viewModelScope.launch {
            // A different account may have an entirely different set of remote IDs.
            val entry = if (old?.user != current.entry.user) current.entry.copy(id = id) else current.entry
            val error = store.change(old, SavedHost(entry, Contact(System.currentTimeMillis(), live.goblins.size,
                HostOverview(entry, live).waiting.size.takeIf { live.mailbox == MailboxFreshness.CURRENT })))
            form.update { it.copy(saving = false, done = error == null, message = error) }
        }
    }

    override fun onCleared() {
        store.discard(alias)
    }
}
