package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.protocol.*
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first

class ConnectionManager(
    parent: CoroutineScope,
    servers: ServerStore,
    private val actions: ActionStore,
    private val contact: (ServerEntry, Contact) -> Unit = { _, _ -> },
    private val diagnostic: ((String) -> Unit)? = null,
    private val errno: (Throwable) -> Int? = { null },
    private val open: suspend (ServerEntry) -> RpcStream,
) : Closeable {
    private val lifetime = SupervisorJob(parent.coroutineContext.job)
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)
    @Volatile var entries = servers.entries().toList()
        private set
    val unconfirmed = actions.outstanding
    private val states = MutableStateFlow<Map<String, Connection>>(entries.associate { it.id to Connection.Offline })
    val connections = states.asStateFlow()
    private val clients = java.util.concurrent.ConcurrentHashMap<String, HostClient>()
    private val terminals = java.util.concurrent.ConcurrentHashMap<HostClient, TerminalTransport>()
    private val connectionIds = java.util.concurrent.atomic.AtomicLong()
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
            if (entry.id in paused) setConnection(entry.id, Connection.SignInFailed)
            else reconnect(entry.id)
        }
    }

    @Synchronized fun overview() = Overview(entries, states.value)

    // Only report state kinds. Connection values can contain private mailbox data.
    private fun setConnection(id: String, state: Connection) {
        val previous = states.value[id]
        states.update { it + (id to state) }
        if (previous?.javaClass != state.javaClass || state is Connection.Connecting && previous != state) {
            diagnostic?.invoke(if (state is Connection.Connecting && state.slow) "state=ConnectingSlow"
                else "state=${state.javaClass.simpleName}")
        }
    }

    // Bound cyclic cause chains. Never format a Throwable or its message.
    private fun failureSummary(failure: Throwable) = buildString {
        generateSequence(failure) { it.cause }.take(8).forEachIndexed { index, error ->
            append(if (index == 0) "failure=" else " cause=")
            append(error.javaClass.simpleName.ifEmpty { "Unknown" })
            errno(error)?.let { append(" errno=$it") }
        }
    }

    enum class RetryTrigger { FOREGROUND, INITIAL_NETWORK, NETWORK_CHANGED, TAILNET_READY }

    @Synchronized fun retryDisconnected(trigger: RetryTrigger) {
        // Sign-in and trust failures require a deliberate retry. Never interrupt an active sign-in.
        entries.filter {
            val state = states.value[it.id]
            if (trigger == RetryTrigger.TAILNET_READY && !it.embedded) return@filter false
            it.id in sleeping || when (trigger) {
                RetryTrigger.FOREGROUND -> state == Connection.NoServer || state is Connection.Incompatible
                RetryTrigger.INITIAL_NETWORK, RetryTrigger.TAILNET_READY -> false
                RetryTrigger.NETWORK_CHANGED -> state is Connection.Live
            }
        }.forEach {
            diagnostic?.invoke("retry=$trigger")
            reconnect(it.id)
        }
    }

    @Synchronized fun reconnect(id: String) {
        val entry = entries.singleOrNull { it.id == id } ?: return
        check(lifetime.isActive)
        sleeping.remove(id)
        workers.remove(id)?.cancel()
        clients.remove(id)?.close()
        setConnection(id, Connection.Connecting())
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            launch {
                delay(30_000)
                synchronized(this@ConnectionManager) {
                    ensureActive()
                    if (states.value[id] is Connection.Connecting) {
                        setConnection(id, Connection.Connecting(slow = true))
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
                    currentCoroutineContext().ensureActive()
                    diagnostic?.invoke(failureSummary(failure))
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
                        diagnostic?.invoke("retry=BACKOFF")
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
        setConnection(id, Connection.Offline)
    }

    private suspend fun publish(id: String, state: Connection) {
        val context = currentCoroutineContext()
        synchronized(this) {
            context.ensureActive()
            clients.remove(id)
            if (state == Connection.Offline) sleeping.add(id)
            setConnection(id, state)
        }
    }

    private suspend fun synchronize(entry: ServerEntry, onRefreshed: () -> Unit) = coroutineScope {
        val stream = open(entry)
        val connected = HostClient.connect(this, stream, conflateSnapshots = true)
        connected.use { client ->
            val connectionId = connectionIds.incrementAndGet()
            fun remember(live: Connection.Live) {
                val overview = HostOverview(entry, live)
                contact(entry, Contact(System.currentTimeMillis(), live.goblins.size,
                    overview.waiting.size.takeIf { live.mailbox == MailboxFreshness.CURRENT }))
            }
            if ("state-subscribe" !in client.initialization.features) {
                publish(entry.id, Connection.Incompatible(Incompatibility.SUBSCRIPTION))
                return@use
            }
            val activity = Channel<Unit>(Channel.CONFLATED)
            launch {
                val instance = client.initialization.instance
                val log = RaidLog(entry.id, instance)
                for (request in activity) {
                    val history = try {
                        log.refresh(client)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A malformed optional history page must not cancel state.subscribe.
                        log.snapshot(failed = true)
                    }
                    synchronized(this@ConnectionManager) {
                        ensureActive()
                        val current = states.value[entry.id] as? Connection.Live
                        if (clients[entry.id] === client && current?.instance == instance)
                            states.update { it + (entry.id to current.copy(history = history)) }
                    }
                }
            }
            val refresh = Channel<ULong>(Channel.CONFLATED)
            var revision: ULong? = null
            launch {
                for (requested in refresh) {
                    val conversations = client.conversations(entry.id)
                    val current = synchronized(this@ConnectionManager) {
                        ensureActive()
                        if (clients[entry.id] === client) {
                            onRefreshed()
                            val live = states.value.getValue(entry.id) as Connection.Live
                            val freshness = if (requested == revision) MailboxFreshness.CURRENT else MailboxFreshness.STALE
                            val updated = live.copy(conversations = conversations, mailbox = freshness)
                            states.update { it + (entry.id to updated) }
                            remember(updated)
                            freshness == MailboxFreshness.CURRENT
                        } else false
                    }
                    if (current) retireSupersededReplies(entry.id, conversations)
                }
            }

            suspend fun install(snapshot: StateSnapshot) {
                fun id(remote: String) = ItemId(entry.id, remote)
                val memberCounts = snapshot.raids.associate { it.id to it.members.size }
                val (running, inactive) = snapshot.sessions.partition { it.state == SessionState.RUNNING }
                fun HostSession.asGoblin(): Goblin {
                    val row = this
                    val activity = if (row.integration == null) null else when (row.agentState) {
                        AgentState.IDLE -> Activity.IDLE
                        AgentState.WORKING -> Activity.WORKING
                        AgentState.WAITING_INPUT, AgentState.WAITING_APPROVAL -> Activity.WAITING
                        AgentState.UNKNOWN -> Activity.UNKNOWN
                    }
                    return Goblin(id(row.id), row.agentName, row.name, activity,
                        row.cwd?.let(::id),
                        row.raid?.let { Raid(id(it.id), it.name, it.paused, memberCounts[it.id]) },
                        row.raid?.role, row.raid?.owner == row.id, scope = row.scope,
                        createdBy = row.createdBy?.id?.let(::id), creatorName = row.createdBy?.agentName,
                        launch = Configuration(row.name, row.configuration, row.options), terminalAttached = row.terminalAttached,
                        terminals = if (row.state == SessionState.RUNNING) row.terminals else emptyList(), exitCode = row.exitCode,
                        acp = row.protocol == AgentProtocol.ACP)
                }
                val goblins = running.map { it.asGoblin() }
                val readOnly = inactive.map { row ->
                    row.asGoblin().copy(activity = null, phase = SessionPhase.valueOf(row.state.name))
                }
                val requests = snapshot.permissions.map { it.domain(entry.id) }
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
                    val dated = requests.map { request ->
                        val prior = old?.requests?.find { it.id == request.id && it.goblin == request.goblin && it.approval == request.approval }
                        if (request.approved == null || prior == null) request
                        else if (prior.approved != null) request.copy(decidedAt = prior.decidedAt)
                        else request.copy(decidedAt = prior.decidedAt ?: System.currentTimeMillis())
                    }
                    val rosters = snapshot.raids.map { it.roster(entry.id, snapshot.instance) }
                    val refreshHistory = changed || old?.rosters != rosters
                    val live = Connection.Live(snapshot.instance, goblins, dated, old?.conversations.orEmpty(),
                        freshness, readOnly, rosters, old?.history, connectionId)
                    clients[entry.id] = client
                    setConnection(entry.id, live)
                    remember(live)
                    if (changed) refresh.trySend(snapshot.messaging.revision)
                    if (refreshHistory && rosters.isNotEmpty()) activity.trySend(Unit)
                }
                // A terminal request settles the risk of applying another decision.
                // Missing records and pending requests prove nothing.
                for (send in unconfirmed.value.values) {
                    if (send.decision != null && requests.any { request ->
                            request.goblin == send.goblin && request.id.remote == send.target &&
                                request.approval == send.approval && (request.approved != null ||
                                request.state in setOf("withdrawn", "expired"))
                        }) resolveIfPending(send)
                }
            }
            if (stream is TerminalTransport) terminals[client] = stream
            try {
                install(client.call(Host.StateSubscribe, EmptyParams).snapshot)
                client.changes.collect { install(it.snapshot) }
            } finally {
                terminals.remove(client)
            }
        }
    }

    @Synchronized fun sharedTerminals(id: ItemId, instance: String, connection: Long): SharedTerminals? {
        val client = clients[id.entry] ?: return null
        fun current(): Goblin? {
            val live = states.value[id.entry] as? Connection.Live ?: return null
            if (clients[id.entry] !== client || live.instance != instance || live.connectionId != connection) return null
            return live.goblins.singleOrNull { it.id == id }
        }
        current() ?: return null
        return SharedTerminals(scope, client, id.remote, ::current)
    }

    @Synchronized fun terminal(id: ItemId, instance: String, shared: String? = null, acp: Boolean = false): TerminalTarget? {
        val client = clients[id.entry] ?: return null
        val transport = terminals[client] ?: return null
        fun current(): Connection.Live? = (states.value[id.entry] as? Connection.Live)?.takeIf { live ->
            clients[id.entry] === client && live.instance == instance &&
                live.goblins.any { it.id == id && (shared != null || it.acp == acp) }
        }
        val live = current() ?: return null
        if (shared != null) {
            val api = sharedTerminals(id, instance, live.connectionId) ?: return null
            fun record() = current()?.goblins?.singleOrNull { it.id == id }?.terminals?.singleOrNull { it.id == shared }
            record() ?: return null
            return TerminalTarget(live.connectionId, attach = { size, diagnostics ->
                check(record()?.attached == false)
                transport.attachShared(id.remote, instance, shared, size, diagnostics)
            }, detachConsumer = { api.detach(shared, it) }, resize = { api.resize(shared, it) },
                close = { api.close(shared) })
        }
        return TerminalTarget(live.connectionId, attach = { size, diagnostics ->
            check(!acp && current()?.goblins?.singleOrNull { it.id == id }?.terminalAttached == false)
            transport.attach(id.remote, instance, size, diagnostics)
        }, attachChat = {
            // Chat may have a fresher sessions.get than the subscription. The
            // pinned attach itself refuses a concurrent viewer without displacing it.
            check(acp && current() != null)
            transport.attachChat(id.remote, instance)
        }, openUpload = { spec ->
            val row = checkNotNull(current()?.goblins?.singleOrNull { it.id == id && acp && it.acp })
            transport.openUpload(id.remote, instance, row.agentName, spec)
        }, openImage = {
            val row = checkNotNull(current()?.goblins?.singleOrNull { it.id == id && acp })
            transport.openImage(id.remote, instance, row.agentName)
        }, detachConsumer = { stillConfirmed ->
            // Finish a dispatched RPC even if the user cancels the pending attach.
            val owner = currentCoroutineContext().job
            scope.async {
                client.call(Host.SessionsDetach, SessionSelectorParams(id.remote)) {
                    owner.ensureActive()
                    check(stillConfirmed())
                    check(current()?.goblins?.singleOrNull { it.id == id }?.terminalAttached == true)
                }.also { check(it.accepted) }
                Unit
            }.await()
        }, readSession = {
            val owner = currentCoroutineContext().job
            scope.async {
                client.call(Host.SessionsGet, SessionSelectorParams(id.remote)) {
                    owner.ensureActive()
                    check(current()?.connectionId == live.connectionId)
                }.also { check(it.id == id.remote && current()?.connectionId == live.connectionId) }
            }.await()
        }, resize = { size ->
            // A cancelled in-flight HostClient call closes RPC. Finish any dispatched
            // resize in the manager, but skip queued calls if the screen has left.
            val owner = currentCoroutineContext().job
            scope.async {
                client.call(Host.SessionsResize,
                    SessionResizeParams(id.remote, size.rows.toUShort(), size.cols.toUShort())) {
                    owner.ensureActive()
                    check(current()?.goblins?.any { it.id == id && it.terminalAttached } == true)
                }.also { check(it.accepted) }
                Unit
            }.await()
        })
    }

    // Retire a duplicate guard only on positive evidence. A missing thread or
    // retained-history gap cannot establish the fate of a pending send.
    private fun retireSupersededReplies(entry: String, conversations: List<Conversation>) {
        for (send in unconfirmed.value.values) {
            if (send.instance != null || send.parent == null || send.goblin.entry != entry) continue
            val thread = conversations.find { it.goblin == send.goblin && it.id.remote == send.target } ?: continue
            val parent = thread.messages.indexOfFirst { it.id.remote == send.parent }
            if (thread.status == "open" || thread.status == "resolved" ||
                parent >= 0 && thread.completeTail && thread.messages.drop(parent + 1).any { !it.fromHuman })
                resolveIfPending(send)
        }
    }

    suspend fun configurations(entry: String, instance: String): Configurations = scope.async {
        val client = clients[entry] ?: return@async Configurations.Unavailable
        if (client.initialization.instance != instance) return@async Configurations.Unavailable
        val result = client.configurations()
        if (clients[entry] === client) result else Configurations.Unavailable
    }.await()

    suspend fun recentProjects(entry: String, instance: String): List<RecentProject> = scope.async {
        val client = clients[entry] ?: return@async emptyList()
        if (client.initialization.instance != instance) return@async emptyList()
        try {
            val history = client.call(Host.HistoryList, EmptyParams)
            val live = states.value[entry] as? Connection.Live
            if (live == null || clients[entry] !== client) return@async emptyList()
            history.records.mapNotNull { row ->
                // A client-selected directory can change independently of the launch directory.
                val path = row.cwd ?: return@mapNotNull null
                RecentProject(ItemId(entry, path), row.updated)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            emptyList()
        }
    }.await()

    suspend fun startWork(work: RunWork): RunResult = scope.async {
        val entry = work.project.entry
        val stale = RunResult.Refused("Host or Raid changed. Nothing was started.")
        val client = clients[entry] ?: return@async stale
        fun live() = (states.value[entry] as? Connection.Live)?.takeIf { clients[entry] === client }
        val run = WorkLauncher(client, actions, work, ::live)
        run.start({ id ->
            withTimeoutOrNull(15_000) {
                fun observed(state: Connection.Live?) = state?.goblins?.singleOrNull { it.id == id }
                    ?: state?.inactive?.singleOrNull { it.id == id && it.phase != SessionPhase.STARTING }
                val snapshot = connections.first {
                    clients[entry] !== client || observed(it[entry] as? Connection.Live) != null
                }
                if (clients[entry] === client) observed(snapshot[entry] as? Connection.Live) else null
            }
        }, { id, confirmed ->
            write(Destination(work.instance, id), work.message, guard = {
                confirmed.canMessage(live(), id)
            })
        })
    }.await()

    private fun resolveIfPending(send: Send) = synchronized(actions) {
        if (unconfirmed.value[send.operation] == send) actions.resolve(send)
    }

    private fun current(target: Destination): HostClient? {
        val entry = target.goblin.entry
        val client = clients[entry] ?: return null
        val live = states.value[entry] as? Connection.Live ?: return null
        if (live.instance != target.instance || live.goblins.none { it.id == target.goblin }) return null
        target.thread?.let { thread ->
            if (thread.goblin != target.goblin || live.mailbox != MailboxFreshness.CURRENT ||
                !thread.completeTail || live.conversations.none { it.id == thread.id && it.goblin == thread.goblin &&
                    it.latest?.id == thread.latest?.id && it.status == thread.status && it.changedAt == thread.changedAt })
                return null
        }
        return client
    }

    private suspend fun HostClient.matches(thread: Conversation): Boolean {
        val fresh = call(Host.ThreadsGet, ThreadGetParams(thread.id.remote))
        return fresh.kind == ThreadKind.HOST && fresh.id == thread.id.remote &&
            fresh.session == thread.goblin.remote && fresh.lastMessage == thread.latest?.id?.remote &&
            fresh.status.wire == thread.status && fresh.statusChangedAt.toLong() == thread.changedAt
    }

    suspend fun write(target: Destination, body: String, parent: String? = null, subject: String? = null,
        guard: () -> Boolean = { true }, direct: Boolean = false, resolved: Boolean = false): Delivery =
        scope.async {
            val thread = target.thread
            val entry = target.goblin.entry
            val send = Send(ItemId(entry, java.util.UUID.randomUUID().toString()), target.goblin, body,
                thread?.id?.remote, parent, instance = target.instance, direct = direct, subject = subject,
                resolved = resolved)
            if (body.isBlank() || parent != null && thread?.messages?.none { it.id.remote == parent } != false ||
                (subject != null || resolved) && thread != null) return@async Delivery.NotSent
            val client = current(target) ?: return@async Delivery.NotSent
            var recorded = false
            var blocked = false
            try {
                if (thread != null && !client.matches(thread)) return@async Delivery.NotSent
                val reply = client.call(Host.MessagesSend, send.params()) {
                    check(current(target) === client && guard())
                    blocked = unconfirmed.value.values.any { it.blocks(send.goblin, send.target, parent, body, direct) }
                    check(!blocked)
                    actions.record(send)
                    recorded = true
                }
                if (!reply.confirms(send)) return@async Delivery.Unconfirmed
                val message = reply.domain(entry)
                if (thread != null) appendReceipt(client, thread, message)
                resolveIfPending(send)
                Delivery.Sent(reply.conversation, message)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                if (blocked) return@async Delivery.Blocked
                if (!recorded) return@async Delivery.NotSent
                directFailure(send, error)?.let { return@async it }
                if (error !is RpcError || error.code !in sendRejections) return@async Delivery.Unconfirmed
                resolveIfPending(send)
                Delivery.NotSent
            }
        }.await()

    /**
     * Repeat an unconfirmed direct message with its own key. The Server returns the
     * recorded message or reports it unconfirmed again, and never submits it twice.
     * After a late refusal nothing was submitted, so the same key may deliver it now.
     */
    suspend fun checkDirect(send: Send): Delivery = scope.async {
        if (!send.direct || unconfirmed.value[send.operation] != send) return@async Delivery.NotSent
        val entry = send.goblin.entry
        val client = clients[entry] ?: return@async Delivery.Unconfirmed
        val live = states.value[entry] as? Connection.Live
        if (live == null || live.instance != send.instance) return@async Delivery.Unconfirmed
        try {
            val reply = client.call(Host.MessagesSend, send.params())
            if (!reply.confirms(send)) return@async Delivery.Unconfirmed
            resolveIfPending(send)
            Delivery.Sent(reply.conversation, reply.domain(entry))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            directFailure(send, error, retry = true) ?: Delivery.Unconfirmed
        }
    }.await()

    /** The Human looked in the agent's chat and settled an unconfirmed direct message. */
    fun dismissDirect(send: Send) {
        // The action store may be a database, which the main thread can't touch.
        if (send.direct) scope.launch { resolveIfPending(send) }
    }

    // -32009 on a direct message means the agent refused it and nothing was recorded.
    // Other rejections precede submission, but on a retry they can't clear an earlier attempt.
    private fun directFailure(send: Send, error: Exception, retry: Boolean = false): Delivery? {
        if (!send.direct) return null
        if (error !is RpcError) return Delivery.Unconfirmed
        return when (error.code) {
            Errors.StaleConflictingClaimRefusedRoutingOrAuditFailure -> {
                resolveIfPending(send)
                Delivery.Refused(error.message.orEmpty())
            }
            in sendRejections -> if (retry) Delivery.Unconfirmed else {
                resolveIfPending(send)
                Delivery.NotSent
            }
            else -> Delivery.Unconfirmed
        }
    }

    private fun Send.params() = MailboxSendParams(operation.remote, Field.Present(goblin.remote), body,
        target?.let { Field.Present(it) } ?: Field.Missing,
        kind = Field.Present(ThreadKind.HOST),
        threadStatus = if (resolved) Field.Present(ThreadStatus.RESOLVED) else Field.Missing,
        subject = subject?.let { Field.Present(it) } ?: Field.Missing,
        inReplyTo = parent?.let { Field.Present(it) } ?: Field.Missing,
        delivery = if (direct) Field.Present(MessageDelivery.DIRECT) else Field.Missing)

    private fun MailboxMessage.confirms(send: Send) = sender == "host" && recipient == send.goblin.remote &&
        body == send.body && inReplyTo == send.parent && conversation.isNotBlank() &&
        (send.target == null || conversation == send.target) &&
        (delivery == Field.Present(MessageDelivery.DIRECT)) == send.direct

    // Publish acceptance before removing the pending guard. Never append over a newer tail.
    @Synchronized private fun appendReceipt(client: HostClient, thread: Conversation, message: Message) {
        val entry = thread.id.entry
        if (clients[entry] !== client) return
        val live = states.value[entry] as? Connection.Live ?: return
        val updated = live.conversations.map { current ->
            if (current.id == thread.id && current.goblin == thread.goblin && current.completeTail &&
                current.latest?.id == thread.latest?.id && current.messages.none { it.id == message.id })
                current.copy(messages = current.messages + message) else current
        }
        states.update { it + (entry to live.copy(conversations = updated)) }
    }

    suspend fun changeStatus(target: Destination): Outcome = mutate(target) { client, before ->
        val thread = requireNotNull(target.thread)
        check(client.matches(thread))
        val status = if (thread.status == "resolved") ThreadStatus.OPEN else ThreadStatus.RESOLVED
        val reply = client.call(Host.ThreadsSetStatus, ThreadStatusParams(java.util.UUID.randomUUID().toString(),
            thread.id.remote, status), before)
        check(reply.id == thread.id.remote && reply.session == target.goblin.remote && reply.status == status)
        thread.id
    }

    suspend fun changeRaid(expected: Roster, action: RaidAction): String = scope.async {
        val entry = expected.raid.id.entry
        val client = clients[entry] ?: return@async "Host disconnected. Nothing was sent."
        RaidChanges(client, actions, expected) {
            (states.value[entry] as? Connection.Live)?.takeIf { clients[entry] === client }
        }.applyChange(action)
    }.await()

    suspend fun stop(target: Destination): Outcome = mutate(target) { client, before ->
        val reply = client.call(Host.SessionsStop, SessionSelectorParams(target.goblin.remote), before)
        target.goblin.takeIf { reply.accepted }
    }

    private suspend fun mutate(target: Destination, call: suspend (HostClient, () -> Unit) -> ItemId?): Outcome =
        scope.async {
            val client = current(target) ?: return@async Outcome.Rejected
            var dispatched = false
            try {
                val id = call(client) {
                    check(current(target) === client)
                    dispatched = true
                } ?: return@async Outcome.Rejected
                Outcome.Accepted(id)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                if (dispatched && failure !is RpcError) Outcome.Unconfirmed else Outcome.Rejected
            }
        }.await()

    fun markRead(instance: String, thread: Conversation) {
        scope.launch {
            val entry = thread.id.entry
            for (message in thread.messages.filter { it.unread && !it.fromHuman }) {
                val client = synchronized(this@ConnectionManager) {
                    val live = states.value[entry] as? Connection.Live ?: return@launch
                    if (live.instance != instance || live.conversations.none {
                            it.id == thread.id && it.goblin == thread.goblin && message in it.messages
                        }) return@launch
                    clients.getValue(entry)
                }
                try {
                    client.call(Host.MessagesRead, MessageReadParams(java.util.UUID.randomUUID().toString(), message.id.remote))
                } catch (_: Exception) {
                    return@launch
                }
            }
        }
    }

    // A status lookup has only the request ID. Bind both ends to the retained approval.
    suspend fun commandResult(instance: String, request: HostRequest): CommandResult? =
        // Closing Review must not interrupt an in-flight RPC and drop the shared stream.
        scope.async { readCommandResult(instance, request) }.await()

    private suspend fun readCommandResult(instance: String, request: HostRequest): CommandResult? {
        if (request.kind != RequestKind.HOST_COMMAND || request.approved != true) return null
        val entry = request.id.entry
        val client = clients[entry] ?: return null
        fun current(): Boolean {
            val live = states.value[entry] as? Connection.Live ?: return false
            return clients[entry] === client && live.instance == instance &&
                live.requests.singleOrNull { it.id == request.id } == request
        }
        return try {
            val job = client.call(Host.HostStatus, HostJobParams(request.id.remote)) { check(current()) }
            if (job is HostJobCompleted && job.request == request.id.remote && current())
                CommandResult(job.exitCode, job.signal) else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
    }

    // A fresh threads.get narrows the race. The pin has no compare-and-send.
    suspend fun act(instance: String, item: WaitingItem, body: String = "", approve: Boolean? = null, reviewed: Boolean = false): Outcome =
        scope.async {
            val entry = item.id.entry
            val thread = item.conversation
            val request = item.request
            val parent = thread?.latestInbox?.id?.remote
            if (request != null && (approve == null || body.isNotEmpty() || request.goblin != item.goblin.id ||
                    !request.decidable || (!reviewed && !request.quick) || item.goblin.project == null) ||
                thread != null && (parent == null || body.isBlank() || approve != null)) return@async Outcome.Rejected
            val send = Send(ItemId(entry, java.util.UUID.randomUUID().toString()), item.goblin.id,
                body, item.id.remote, parent, approve, request?.approval)
            // beforeWrite owns the HostClient monitor. Never take the manager lock there.
            fun current(): HostClient? {
                val active = clients[entry] ?: return null
                val live = states.value[entry] as? Connection.Live ?: return null
                if (live.instance != instance || unconfirmed.value.values.any(item::matches)) return null
                if (request != null) {
                    val goblin = live.goblins.singleOrNull { it.id == request.goblin } ?: return null
                    if (goblin.phase != SessionPhase.RUNNING || request.context(goblin) != request.context(item.goblin) ||
                        live.requests.singleOrNull { it.id == request.id } != request) return null
                } else if (item.goblin !in live.goblins) return null
                if (thread != null && (live.mailbox != MailboxFreshness.CURRENT ||
                        thread.status != "blocking" || thread.latestInbox?.fromHuman != false || thread !in live.conversations)) return null
                return active
            }
            val client = current() ?: return@async Outcome.Rejected
            var recorded = false
            fun beforeWrite() {
                check(current() === client)
                actions.record(send)
                recorded = true
            }
            try {
                val result = if (request != null) {
                    val reply = client.call(Host.PermissionsDecide, PermissionDecisionParams(
                        item.goblin.id.remote, request.id.remote, request.approval, checkNotNull(approve)
                    ), ::beforeWrite)
                    if (!reply.accepted || reply.request != request.id.remote || reply.approved != approve)
                        return@async Outcome.Unconfirmed
                    synchronized(this@ConnectionManager) {
                        val live = states.value[entry] as? Connection.Live
                        if (clients[entry] === client && live != null && request in live.requests) {
                            val decided = request.copy(state = "decided", approved = approve,
                                decidedAt = System.currentTimeMillis())
                            states.update { it + (entry to live.copy(requests = live.requests.map { r ->
                                if (r == request) decided else r
                            })) }
                        }
                    }
                    Outcome.Accepted(request.id)
                } else {
                    val latest = client.call(Host.ThreadsGet, ThreadGetParams(item.id.remote))
                    if (latest.id != item.id.remote || latest.session != item.goblin.id.remote ||
                        latest.lastMessage != thread?.latest?.id?.remote || latest.status != ThreadStatus.BLOCKING ||
                        latest.statusChangedAt.toLong() != thread?.changedAt) return@async Outcome.Rejected
                    val reply = client.call(Host.MessagesSend, MailboxSendParams(send.operation.remote,
                        Field.Present(item.goblin.id.remote), body, Field.Present(item.id.remote),
                        kind = Field.Present(ThreadKind.HOST), inReplyTo = Field.Present(checkNotNull(parent))
                    ), ::beforeWrite)
                    if (reply.sender != "host" || reply.recipient != item.goblin.id.remote ||
                        reply.conversation != item.id.remote || reply.inReplyTo != parent || reply.body != body)
                        return@async Outcome.Unconfirmed
                    appendReceipt(client, checkNotNull(thread), reply.domain(entry))
                    Outcome.Accepted(ItemId(entry, reply.id))
                }
                resolveIfPending(send)
                result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!recorded) return@async Outcome.Rejected
                if (failure !is RpcError || failure.code !in
                    (if (request == null) sendRejections else decisionRejections)) return@async Outcome.Unconfirmed
                resolveIfPending(send)
                Outcome.Rejected
            }
        }.await()

    // Once admitted, the manager owns the RPC even if the screen stops awaiting it.
    suspend fun send(send: Send): Outcome {
        currentCoroutineContext().ensureActive()
        val entry = send.goblin.entry
        val client = synchronized(this) {
            if (send.target != null || send.parent != null || send.decision != null) return Outcome.Rejected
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
            messages.map { it.domain(entry) }, thread.subject, thread.unread > 0uL,
            thread.statusChangedAt.toLong(), messages.lastOrNull()?.id == thread.lastMessage)
    }
}

// Pinned mailbox.execute rejects these before commit. A failed response queue closes
// the connection and supplies no correlated rejection (protocol/README.md).
private val decisionRejections = setOf(
    Errors.InvalidParams, Errors.RecordAbsentOrUnavailable,
    Errors.StaleConflictingClaimRefusedRoutingOrAuditFailure,
)
private val sendRejections = setOf(
    Errors.InvalidParams, Errors.RecordAbsentOrUnavailable,
    Errors.StaleConflictingClaimRefusedRoutingOrAuditFailure, Errors.MailboxAuditCapacityReached,
)

private fun MailboxMessage.domain(entry: String) = Message(ItemId(entry, id), body, sender == "host",
    createdAt.toLong(), type == Field.Present(MessageType.QUESTION),
    (question as? Field.Present)?.value?.options.orEmpty(), readAt == Field.Missing, inReplyTo,
    threadStatus == Field.Present(ThreadStatus.BLOCKING),
    ((question as? Field.Present)?.value?.recommendation as? Field.Present)?.value,
    (question as? Field.Present)?.value?.context.orEmpty(), readAt is Field.Present,
    delivery == Field.Present(MessageDelivery.DIRECT))
