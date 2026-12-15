package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.protocol.*
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class ConnectionManager(
    parent: CoroutineScope,
    servers: ServerStore,
    private val actions: ActionStore,
    private val contact: (ServerEntry, Contact) -> Unit = { _, _ -> },
    private val open: suspend (ServerEntry) -> RpcStream,
) : Closeable {
    private val lifetime = SupervisorJob(parent.coroutineContext.job)
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)
    @Volatile var entries = servers.entries().toList()
        private set
    val unconfirmed = actions.outstanding
    private val states = MutableStateFlow<Map<String, Connection>>(entries.associate { it.id to Connection.Offline })
    val connections = states.asStateFlow()
    private val clients = mutableMapOf<String, HostClient>()
    private val workers = mutableMapOf<String, Job>()
    // The UI remains offline during a background attempt. Wake only workers still in backoff.
    private val sleeping = mutableSetOf<String>()

    init {
        require(states.value.size == entries.size)
        entries.forEach { reconnect(it.id) }
    }

    @Synchronized fun replace(next: List<ServerEntry>, paused: Set<String> = emptySet()) {
        require(next.distinctBy { it.id }.size == next.size)
        val previous = entries
        for (old in previous - next.toSet()) {
            sleeping.remove(old.id)
            workers.remove(old.id)?.cancel()
            clients.remove(old.id)?.close()
            states.update { it - old.id }
        }
        entries = next.toList()
        for (entry in next - previous.toSet()) {
            if (entry.id in paused) states.update { it + (entry.id to Connection.SignInFailed) }
            else reconnect(entry.id)
        }
    }

    @Synchronized fun overview() = Overview(entries, states.value)

    enum class RetryTrigger { FOREGROUND, INITIAL_NETWORK, NETWORK_CHANGED }

    @Synchronized fun retryDisconnected(trigger: RetryTrigger) {
        // Sign-in and trust failures require a deliberate retry. Never interrupt an active sign-in.
        entries.filter {
            val state = states.value[it.id]
            it.id in sleeping || when (trigger) {
                RetryTrigger.FOREGROUND -> state == Connection.NoServer || state is Connection.Incompatible
                RetryTrigger.INITIAL_NETWORK -> false
                RetryTrigger.NETWORK_CHANGED -> state is Connection.Live
            }
        }.forEach { reconnect(it.id) }
    }

    @Synchronized fun reconnect(id: String) {
        val entry = entries.singleOrNull { it.id == id } ?: return
        check(lifetime.isActive)
        sleeping.remove(id)
        workers.remove(id)?.cancel()
        clients.remove(id)?.close()
        states.update { it + (id to Connection.Connecting()) }
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            launch {
                delay(30_000)
                synchronized(this@ConnectionManager) {
                    ensureActive()
                    if (states.value[id] is Connection.Connecting) {
                        states.update { it + (id to Connection.Connecting(slow = true)) }
                    }
                }
            }
            var backoff = 1000L
            while (isActive) {
                try {
                    synchronize(entry) { backoff = 1000L }
                    return@launch
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (failure is ConnectionFailure) {
                        publish(id, failure.state)
                        return@launch
                    }
                    val reason = when (failure) {
                        is ResponseTooLarge -> Incompatibility.FRAME_LIMIT
                        is InvalidSnapshot -> Incompatibility.INVALID_SNAPSHOT
                        is InvalidHandshake -> Incompatibility.HANDSHAKE
                        is InvalidResult -> Incompatibility.INVALID_RESULT
                        is RpcError -> if (failure.code == Errors.UnsupportedApiVersion) Incompatibility.HANDSHAKE else null
                        else -> null
                    }
                    if (reason != null) {
                        publish(id, Connection.Incompatible(reason, (failure as? InvalidHandshake)?.api))
                        return@launch
                    }
                    publish(id, Connection.Offline)
                    delay(backoff)
                    synchronized(this@ConnectionManager) {
                        ensureActive()
                        sleeping.remove(id)
                    }
                    backoff = minOf(60_000L, backoff * 2)
                }
            }
        }
        workers[id] = worker
        worker.start()
    }

    private fun offline(id: String) {
        clients.remove(id)?.close()
        states.update { it + (id to Connection.Offline) }
    }

    private suspend fun publish(id: String, state: Connection) {
        val context = currentCoroutineContext()
        synchronized(this) {
            context.ensureActive()
            clients.remove(id)
            if (state == Connection.Offline) sleeping.add(id)
            states.update { it + (id to state) }
        }
    }

    private suspend fun synchronize(entry: ServerEntry, onRefreshed: () -> Unit) = coroutineScope {
        val stream = open(entry)
        val connected = HostClient.connect(this, stream, conflateSnapshots = true)
        connected.use { client ->
            fun remember(live: Connection.Live) {
                val overview = HostOverview(entry, live)
                contact(entry, Contact(System.currentTimeMillis(), live.goblins.size,
                    overview.waiting.size.takeIf { live.mailbox == MailboxFreshness.CURRENT }))
            }
            if ("state-subscribe" !in client.initialization.features) {
                publish(entry.id, Connection.Incompatible(Incompatibility.SUBSCRIPTION))
                return@use
            }
            val refresh = Channel<ULong>(Channel.CONFLATED)
            var revision: ULong? = null
            launch {
                for (requested in refresh) {
                    val conversations = client.conversations(entry.id)
                    synchronized(this@ConnectionManager) {
                        ensureActive()
                        if (clients[entry.id] === client) {
                            onRefreshed()
                            val live = states.value.getValue(entry.id) as Connection.Live
                            val freshness = if (requested == revision) MailboxFreshness.CURRENT else MailboxFreshness.STALE
                            val updated = live.copy(conversations = conversations, mailbox = freshness)
                            states.update { it + (entry.id to updated) }
                            remember(updated)
                        }
                    }
                }
            }

            suspend fun install(snapshot: StateSnapshot) {
                fun id(remote: String) = ItemId(entry.id, remote)
                val memberCounts = snapshot.raids.associate { it.id to it.members.size }
                val goblins = snapshot.sessions.filter { it.state == SessionState.RUNNING }.map { row ->
                    val activity = if (row.integration == null) null else when (row.agentState) {
                        AgentState.IDLE -> Activity.IDLE
                        AgentState.WORKING -> Activity.WORKING
                        AgentState.WAITING_INPUT, AgentState.WAITING_APPROVAL -> Activity.WAITING
                        AgentState.UNKNOWN -> Activity.UNKNOWN
                    }
                    Goblin(id(row.id), row.agentName, row.name, activity,
                        (row.checkout ?: row.cwd)?.let(::id),
                        row.raid?.let { Raid(id(it.id), it.name, it.paused, memberCounts[it.id]) },
                        row.raid?.role, row.raid?.owner == row.id, hasCheckout = row.checkout != null)
                }
                val requests = snapshot.permissions.map {
                    val kind = when (it.kind) {
                        PermissionRecordKind.PACKAGE -> RequestKind.PACKAGE
                        PermissionRecordKind.DOCKER -> RequestKind.DOCKER
                        PermissionRecordKind.DEVSHELL -> RequestKind.DEV_SHELL
                        PermissionRecordKind.HOST_COMMAND -> RequestKind.HOST_COMMAND
                        PermissionRecordKind.PORT -> RequestKind.PORT
                        PermissionRecordKind.RAID_OWNER -> RequestKind.RAID_OWNER
                    }
                    HostRequest(id(it.id), id(it.session), it.state, kind)
                }
                val context = currentCoroutineContext()
                synchronized(this@ConnectionManager) {
                    context.ensureActive()
                    val changed = revision != snapshot.messaging.revision
                    revision = snapshot.messaging.revision
                    val old = if (clients[entry.id] === client) states.value[entry.id] as? Connection.Live else null
                    val freshness = when {
                        old == null || old.mailbox == MailboxFreshness.LOADING -> MailboxFreshness.LOADING
                        changed -> MailboxFreshness.STALE
                        else -> old.mailbox
                    }
                    val live = Connection.Live(snapshot.instance, goblins, requests, old?.conversations.orEmpty(), freshness)
                    clients[entry.id] = client
                    states.update { it + (entry.id to live) }
                    remember(live)
                    if (changed) refresh.trySend(snapshot.messaging.revision)
                }
            }
            install(client.call(Host.StateSubscribe, EmptyParams).snapshot)
            client.changes.collect { install(it.snapshot) }
        }
    }

    // Once admitted, the manager owns the RPC even if the screen stops awaiting it.
    suspend fun send(send: Send): Outcome {
        currentCoroutineContext().ensureActive()
        val entry = send.goblin.entry
        val client = synchronized(this) {
            if (actions.hasUsed(send.operation)) return Outcome.DuplicateKey
            if (!lifetime.isActive) return Outcome.Rejected
            val live = states.value[entry] as? Connection.Live ?: return Outcome.Rejected
            if (live.goblins.none { it.id == send.goblin }) return Outcome.Rejected
            clients.getValue(entry)
        }
        // Closing the manager can cancel the Deferred just as dispatch resolves
        // a receipt. Keep the definite outcome for a caller that is still active.
        var completed: Outcome? = null
        val operation = scope.async(start = CoroutineStart.UNDISPATCHED) {
            dispatch(client, send).also { completed = it }
        }
        return try {
            operation.await()
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (lifetime.isActive) throw cancelled
            completed ?: if (unconfirmed.value[send.operation] == send) Outcome.Unconfirmed else Outcome.Rejected
        }
    }

    private suspend fun dispatch(client: HostClient, send: Send): Outcome {
        var recorded = false
        val outcome = try {
            val message = client.call(Host.MessagesSend, MailboxSendParams(
                send.operation.remote, Field.Present(send.goblin.remote), send.body,
                kind = Field.Present(ThreadKind.HOST),
            )) {
                if (actions.hasUsed(send.operation)) throw DuplicateOperation()
                val live = states.value[send.goblin.entry] as? Connection.Live
                require(live?.goblins?.any { it.id == send.goblin } == true)
                actions.record(send)
                recorded = true
            }
            if (message.recipient != send.goblin.remote || message.body != send.body) return Outcome.Unconfirmed
            Outcome.Accepted(ItemId(send.goblin.entry, message.id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is DuplicateOperation) return Outcome.DuplicateKey
            if (!recorded) return Outcome.Rejected
            if (failure !is RpcError || failure.code !in sendRejections) return Outcome.Unconfirmed
            Outcome.Rejected
        }
        synchronized(this) {
            if (!lifetime.isActive) return Outcome.Unconfirmed
            actions.resolve(send)
            return outcome
        }
    }

    @Synchronized override fun close() {
        lifetime.cancel()
        entries.forEach { offline(it.id) }
    }
}

private suspend fun <T> pages(
    method: String,
    fetch: suspend (Field<ULong>) -> Pair<List<T>, ULong>,
): List<T> = buildList {
    var cursor = 0uL
    while (true) {
        val (items, next) = fetch(Field.Present(cursor))
        if (items.isEmpty()) break
        if (next <= cursor) throw InvalidResult(method, IllegalArgumentException("Mailbox cursor did not advance"))
        addAll(items)
        cursor = next
    }
}

private suspend fun HostClient.conversations(entry: String): List<Conversation> {
    fun id(remote: String) = ItemId(entry, remote)
    val threads = pages(Host.ThreadsList.name) { after ->
        call(Host.ThreadsList, ThreadListParams(after)).let { it.threads to it.cursor }
    }
    return threads.filter { it.kind == ThreadKind.HOST }.map { thread ->
        val messages = pages(Host.MessagesList.name) { after ->
            call(Host.MessagesList, MessageListParams(thread.id, after)).let { it.messages to it.cursor }
        }
        Conversation(id(thread.id), id(thread.session), thread.status.wire,
            messages.map { Message(id(it.id), it.body, it.sender == "host") }, thread.subject, thread.unread > 0uL)
    }
}

// Pinned mailbox.execute rejects these before commit. A failed response queue closes
// the connection and supplies no correlated rejection (protocol/README.md).
private val sendRejections = setOf(
    Errors.InvalidParams, Errors.RecordAbsentOrUnavailable,
    Errors.StaleConflictingClaimRefusedRoutingOrAuditFailure, Errors.MailboxAuditCapacityReached,
)
