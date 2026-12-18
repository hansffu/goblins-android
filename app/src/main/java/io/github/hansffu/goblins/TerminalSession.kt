package io.github.hansffu.goblins

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.Connection
import io.github.hansffu.goblins.domain.ItemId
import io.github.hansffu.goblins.protocol.RpcError
import io.github.hansffu.goblins.protocol.SessionState
import io.github.hansffu.goblins.protocol.SessionTerminal
import io.github.hansffu.goblins.sync.*
import io.github.hansffu.goblins.ui.components.plain
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

internal const val MIN_TERMINAL_ROWS = 12

internal enum class TerminalStatus {
    Connecting, TakingOver, Reattaching, Starting, Live, Background, Detached, Checking,
    Busy, Taken, TakenWhileAway, Cancelled, Stopped, Lost, Restarted, Unsupported, Failed, Ended, Closing
}

/** Owned by the navigation entry so rotation changes geometry without a second attach. */
internal class TerminalSession(
    private val manager: ConnectionManager,
    private val id: ItemId,
    private val instance: String,
    restored: Boolean,
    private val initialConnection: Long? = null,
    takeover: Boolean = false,
    val shared: SessionTerminal? = null,
) : ViewModel() {
    private val dimensions = MutableStateFlow<GridSize?>(null)
    private val image = MutableStateFlow<TerminalFrame?>(null)
    private val state = MutableStateFlow(when {
        restored && shared != null -> TerminalStatus.Cancelled
        restored -> TerminalStatus.Detached
        takeover -> TerminalStatus.TakingOver
        else -> TerminalStatus.Connecting
    })
    private val diagnostic = MutableStateFlow<String?>(null)
    val frame = image.asStateFlow()
    val status = state.asStateFlow()
    val error = diagnostic.asStateFlow()
    private var attempt: Job? = null
    private var closing: Job? = null
    private var closeRequested = false
    var connectionId: Long? = initialConnection
        private set
    var confirmedExitCode: Int? = null
        private set
    private var commands: Channel<Event>? = null

    private sealed interface Event {
        class Feed(val bytes: ByteArray) : Event
        class Scroll(val lines: Int) : Event
        class Wheel(val lines: Int, val col: Int, val row: Int, val width: Int, val height: Int) : Event
        class Input(val encode: (NativeTerminal) -> ByteArray) : Event
        class Resize(val size: GridSize) : Event
        data object Draw : Event
        data object End : Event
    }

    fun size(cols: Int, rows: Int) {
        if (shared != null && state.value in listOf(TerminalStatus.Ended, TerminalStatus.Checking, TerminalStatus.Closing)) return
        val limit = if (shared == null) 1000 else 500
        // Pan vertically in a short viewport, but still fit the width after zoom or rotation.
        val targetRows = if (rows < MIN_TERMINAL_ROWS) dimensions.value?.rows ?: MIN_TERMINAL_ROWS else rows
        dimensions.value = GridSize(cols.coerceIn(1, limit), targetRows.coerceAtMost(limit))
        if (attempt == null && state.value in listOf(TerminalStatus.Connecting, TerminalStatus.TakingOver))
            connect(state.value, initialConnection)
    }

    fun text(text: String) = submit(Event.Input { text.encodeToByteArray() })
    fun key(name: String, ctrl: Boolean = false) = submit(Event.Input { it.key(name, ctrl) })
    fun paste(text: String) = submit(Event.Input { it.paste(text) })
    fun scroll(lines: Int) = submit(Event.Scroll(lines))
    fun wheel(lines: Int, col: Int, row: Int, width: Int, height: Int) =
        submit(Event.Wheel(lines, col, row, width, height))

    private fun submit(event: Event) {
        if (state.value != TerminalStatus.Live) return
        if (commands?.trySend(event)?.isFailure == true && event is Event.Input) {
            detach()
            diagnostic.value = "Input queue full. Check the last input before retrying."
            state.value = TerminalStatus.Failed
        }
    }

    fun foreground(visible: Boolean) {
        if (visible) {
            if (state.value == TerminalStatus.Background) connect(TerminalStatus.Reattaching)
            return
        }
        if (shared != null && state.value in listOf(TerminalStatus.Checking, TerminalStatus.Closing,
                TerminalStatus.Busy, TerminalStatus.Lost)) return release(TerminalStatus.Background)
        val next = when (state.value) {
            TerminalStatus.Live, TerminalStatus.Reattaching -> TerminalStatus.Background
            TerminalStatus.Connecting, TerminalStatus.TakingOver,
            TerminalStatus.Starting -> TerminalStatus.Cancelled
            else -> return
        }
        release(next)
    }

    fun detach() = release(TerminalStatus.Cancelled)

    private fun release(next: TerminalStatus) {
        commands = null
        attempt?.cancel()
        closing?.cancel()
        state.value = next
    }

    private fun live() = (manager.connections.value[id.entry] as? Connection.Live)?.takeIf { it.instance == instance }
    private fun busy(): Boolean {
        val row = live()?.goblins?.singleOrNull { it.id == id } ?: return false
        return if (shared == null) row.terminalAttached else row.terminals.any { it.id == shared.id && it.attached }
    }

    fun takeOver() {
        if (shared != null && state.value == TerminalStatus.Busy) connect(TerminalStatus.TakingOver, connectionId)
    }

    fun closeShared() {
        val terminal = shared ?: return
        if (state.value != TerminalStatus.Live) return
        val target = manager.terminal(id, instance, terminal.id) ?: return
        if (target.connectionId != connectionId) return
        closeRequested = true
        state.value = TerminalStatus.Closing
        // Keep reading through EOF. Acceptance alone is not evidence of exit.
        closing = viewModelScope.launch {
            try {
                target.close!!()
            } catch (_: Exception) {
                ensureActive()
                if (state.value == TerminalStatus.Closing && target.connectionId == connectionId) {
                    closeRequested = false
                    diagnostic.value = "Could not confirm close. Check the terminal before retrying."
                    state.value = TerminalStatus.Live
                }
            }
        }
    }

    private suspend fun freshShared(connection: Long): SessionTerminal? {
        val api = checkNotNull(manager.sharedTerminals(id, instance, connection))
        return api.list().singleOrNull { it.id == checkNotNull(shared).id }
    }

    init {
        if (shared != null) viewModelScope.launch {
            // A reconnect can race the old reader's failure in either order.
            combine(state, manager.connections) { status, connections ->
                status to (connections[id.entry] as? Connection.Live)
            }.collect { (status, host) ->
                if (status == TerminalStatus.Lost && state.value == status && host?.instance == instance &&
                    host.connectionId != connectionId && host.goblins.any { it.id == id })
                    connect(TerminalStatus.Reattaching)
            }
        }
        viewModelScope.launch {
            manager.connections.collect { connections ->
                if (state.value == TerminalStatus.Cancelled) return@collect
                val host = connections[id.entry] as? Connection.Live
                if (shared != null && state.value == TerminalStatus.Busy && host?.connectionId != connectionId)
                    state.value = TerminalStatus.Lost
                host ?: return@collect
                when {
                    host.instance != instance -> state.value = TerminalStatus.Restarted
                    host.inactive.any { it.id == id } || shared != null && host.goblins.none { it.id == id } ->
                        state.value = TerminalStatus.Stopped
                    else -> return@collect
                }
                attempt?.cancel()
            }
        }
    }

    fun reattach() {
        if (state.value in listOf(TerminalStatus.Detached, TerminalStatus.Lost, TerminalStatus.Failed))
            connect(TerminalStatus.Connecting)
    }

    private fun connect(mode: TerminalStatus, expectedConnection: Long? = null) {
        val size = dimensions.value ?: return
        val previous = attempt
        val returning = mode == TerminalStatus.Reattaching
        val occupied = if (returning && shared == null) TerminalStatus.TakenWhileAway else TerminalStatus.Busy
        diagnostic.value = null
        state.value = mode
        attempt = viewModelScope.launch {
            previous?.join()
            ensureActive()
            if (returning) {
                // The Host can still be reconnecting when the Activity starts.
                val host = withTimeoutOrNull(30_000) {
                    manager.connections.first { map ->
                        val connection = map[id.entry]
                        connection !is Connection.Connecting && connection != Connection.Offline
                    }[id.entry] as? Connection.Live
                }
                if (host == null || host.instance != instance) {
                    state.value = if (host == null) TerminalStatus.Lost else TerminalStatus.Restarted
                    return@launch
                }
            }
            if (shared != null) {
                val connection = live()?.connectionId
                if (connection == null || expectedConnection != null && connection != expectedConnection) {
                    state.value = TerminalStatus.Lost
                    return@launch
                }
                connectionId = connection
                try {
                    val row = freshShared(connection)
                    if (row == null) {
                        state.value = TerminalStatus.Ended
                        return@launch
                    }
                    // A create reply and the first subscribed row may arrive in either order.
                    withTimeoutOrNull(3000) {
                        manager.connections.first { map ->
                            val current = map[id.entry] as? Connection.Live
                            current?.connectionId != connection ||
                                current.goblins.singleOrNull { it.id == id }?.terminals?.any { it.id == shared.id } == true
                        }
                    }
                    if (live()?.connectionId != connection) {
                        state.value = TerminalStatus.Lost
                        return@launch
                    }
                    if (row.attached && mode != TerminalStatus.TakingOver && !returning) {
                        state.value = TerminalStatus.Busy
                        return@launch
                    }
                } catch (_: Exception) {
                    ensureActive()
                    state.value = TerminalStatus.Lost
                    return@launch
                }
            }
            val target = manager.terminal(id, instance, shared?.id)
            if (target == null || expectedConnection != null && target.connectionId != expectedConnection) {
                state.value = if (live()?.inactive?.any { it.id == id } == true) TerminalStatus.Stopped else TerminalStatus.Lost
                return@launch
            }
            connectionId = target.connectionId
            val owner = currentCoroutineContext().job
            val released = CompletableDeferred<Unit>()
            val monitor = launch(start = CoroutineStart.UNDISPATCHED) {
                var attached = false
                manager.connections.collect { map ->
                    val host = map[id.entry] as? Connection.Live
                    val row = host?.goblins?.find { it.id == id }
                    when {
                        host != null && host.instance != instance -> state.value = TerminalStatus.Restarted
                        host?.inactive?.any { it.id == id } == true -> state.value = TerminalStatus.Stopped
                        host?.connectionId != target.connectionId || row == null -> state.value = TerminalStatus.Lost
                        busy() -> { attached = true; return@collect }
                        else -> {
                            released.complete(Unit)
                            if (!attached || state.value != TerminalStatus.Live) {
                                attached = false
                                return@collect
                            }
                            // A release can precede both stdout EOF and the stopped snapshot.
                            // Let the reader drain the final output before checking the Host.
                            commands = null
                            state.value = TerminalStatus.Checking
                            return@collect
                        }
                    }
                    owner.cancel()
                }
            }
            val stderr = Diagnostics {
                viewModelScope.launch {
                    if (owner.isActive && state.value == TerminalStatus.Connecting) state.value = TerminalStatus.Starting
                }
            }
            val events = Channel<Event>(64)
            commands = events
            try {
                ensureActive()
                if (mode == TerminalStatus.TakingOver && busy()) {
                    try {
                        target.detachConsumer { !released.isCompleted }
                    } catch (failure: Exception) {
                        ensureActive()
                        // It may have become free while the RPC was queued.
                        if (busy() && !released.isCompleted) throw failure
                    }
                    // A quick competitor may hide the intervening free snapshot.
                    withTimeoutOrNull(5000) { released.await() }
                } else if (returning && busy()) {
                    // The RPC update for our own EOF can trail channel close.
                    withTimeoutOrNull(500) { released.await() }
                }
                if (busy()) {
                    state.value = occupied
                    return@launch
                }
                val closed = withContext(Dispatchers.IO) {
                    val channel = target.attach(size, stderr)
                    channel.use {
                        ensureActive()
                        val snapshot = runInterruptible { channel.input.readTerminalSnapshot() }
                        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { thread ->
                            withContext(thread) {
                                NativeTerminal(snapshot, size.cols, size.rows).use { terminal ->
                                    val initialFrame = terminal.frame()
                                    withContext(Dispatchers.Main) {
                                        image.value = initialFrame
                                        state.value = TerminalStatus.Live
                                    }
                                    pump(channel, target, terminal, size, events)
                                }
                            }
                        }
                    }
                    channel.exitStatus
                }
                if (closed != 0) diagnostic.value = stderr.message().ifEmpty { null }
                resolveEnd(target, closed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                if (state.value in listOf(TerminalStatus.Live, TerminalStatus.Checking, TerminalStatus.Closing)) {
                    resolveEnd(target, -1)
                    return@launch
                }
                if (shared != null && failure !is IllegalArgumentException) {
                    state.value = try {
                        val row = freshShared(target.connectionId)
                        when {
                            row == null -> TerminalStatus.Ended
                            row.attached -> TerminalStatus.Busy
                            else -> TerminalStatus.Failed
                        }
                    } catch (_: Exception) {
                        ensureActive()
                        TerminalStatus.Lost
                    }
                    return@launch
                }
                val message = stderr.message()
                diagnostic.value = message.ifEmpty { null }
                state.value = when {
                    live()?.connectionId != target.connectionId -> TerminalStatus.Lost
                    live()?.inactive?.any { it.id == id } == true -> TerminalStatus.Stopped
                    failure is IllegalArgumentException -> TerminalStatus.Unsupported
                    busy() || message.contains("already attached", ignoreCase = true) -> occupied
                    else -> TerminalStatus.Failed
                }
            } finally {
                monitor.cancel()
                events.cancel()
                if (commands === events) commands = null
            }
        }
    }

    // The CLI reports the payload exit code, including zero for both a normal
    // stop and a detach. The snapshot subscription can lag behind stdout EOF.
    private suspend fun resolveEnd(target: TerminalTarget, exitStatus: Int) {
        commands = null
        state.value = TerminalStatus.Checking
        val host = live()
        if (host?.connectionId != target.connectionId) {
            state.value = TerminalStatus.Lost
            return
        }
        if (host.inactive.any { it.id == id }) {
            state.value = TerminalStatus.Stopped
            return
        }
        if (shared != null) {
            val row = try {
                var current = freshShared(target.connectionId)
                // A close can release stdout before the record is removed.
                if (closeRequested && current != null) {
                    withTimeoutOrNull(3000) {
                        manager.connections.first { map ->
                            val latest = map[id.entry] as? Connection.Live
                            latest?.connectionId != target.connectionId ||
                                latest.goblins.singleOrNull { it.id == id }?.terminals?.none { it.id == shared.id } != false
                        }
                    }
                    current = freshShared(target.connectionId)
                }
                closeRequested = false
                current
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                state.value = TerminalStatus.Lost
                return
            }
            diagnostic.value = null
            when {
                row == null -> state.value = TerminalStatus.Ended
                row.attached -> state.value = TerminalStatus.Busy
                else -> connect(TerminalStatus.Reattaching)
            }
            return
        }
        val row = try {
            target.readSession()
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        state.value = when {
            live()?.inactive?.any { it.id == id } == true -> TerminalStatus.Stopped
            row == null || live()?.connectionId != target.connectionId -> TerminalStatus.Lost
            row.state in listOf(SessionState.STOPPING, SessionState.STOPPED, SessionState.FAILED) -> {
                confirmedExitCode = row.exitCode
                TerminalStatus.Stopped
            }
            row.state == SessionState.RUNNING && !row.terminalComplete && exitStatus == 0 &&
                (row.terminalDetached || row.terminalAttached) -> TerminalStatus.Taken
            else -> TerminalStatus.Lost
        }
    }

    // Only this coroutine touches native state. The IO reader applies backpressure
    // to output, while a burst of changes needs just one render per frame.
    private suspend fun pump(channel: TerminalChannel, target: TerminalTarget, terminal: NativeTerminal,
                             initial: GridSize, events: Channel<Event>) = coroutineScope {
        // JSch may wait for remote window space during a paste. Cancellation
        // must release this channel without waiting for its writer to return.
        val writing = AtomicBoolean()
        val guard = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { if (writing.get()) channel.abort() }
        }
        val ended = AtomicBoolean()
        val sizing = launch {
            var last = initial
            dimensions.filterNotNull().collect { size ->
                if (last != size) {
                    // The attach snapshot can precede the RPC status update.
                    manager.connections.first { busy() }
                    if (state.value != TerminalStatus.Live) return@collect
                    try {
                        target.resize(size)
                    } catch (_: RpcError) {
                        // Only a correlated refusal leaves the current grid usable.
                        return@collect
                    }
                    events.send(Event.Resize(size))
                    last = size
                }
            }
        }
        val reader = launch(Dispatchers.IO) {
            val buffer = ByteArray(16 * 1024)
            while (isActive) {
                val count = runInterruptible { channel.input.read(buffer) }
                if (count < 0) break
                events.send(Event.Feed(buffer.copyOf(count)))
            }
            ended.set(true)
            sizing.cancel()
            withContext(Dispatchers.Main) {
                commands = null
                state.value = TerminalStatus.Checking
            }
            events.send(Event.End)
        }
        var redraw: Job? = null
        fun send(bytes: ByteArray) {
            if (ended.get() || state.value != TerminalStatus.Live || bytes.isEmpty()) return
            writing.set(true)
            try {
                ensureActive()
                channel.output.write(bytes)
                channel.output.flush()
            } finally {
                writing.set(false)
            }
        }
        for (event in events) {
            ensureActive()
            when (event) {
                is Event.Feed -> send(terminal.feed(event.bytes))
                is Event.Scroll -> terminal.scroll(event.lines)
                is Event.Wheel -> {
                    send(terminal.wheel(event.lines, event.col, event.row, event.width, event.height))
                    continue // The remote redraw arrives in Feed.
                }
                is Event.Input -> {
                    terminal.scroll(Int.MIN_VALUE)
                    send(event.encode(terminal))
                }
                is Event.Resize -> send(terminal.resize(event.size.cols, event.size.rows))
                Event.End -> {
                    image.value = terminal.frame()
                    break
                }
                Event.Draw -> {
                    image.value = terminal.frame()
                    redraw = null
                    continue
                }
            }
            if (redraw == null) redraw = launch { delay(16); events.send(Event.Draw) }
        }
        redraw?.cancel()
        guard.cancel()
        reader.cancel()
        sizing.cancel()
    }
}

private class Diagnostics(private val starting: () -> Unit) : OutputStream() {
    private val bytes = ByteArrayOutputStream()
    @Synchronized override fun write(b: Int) {
        if (bytes.size() >= 1200) return
        bytes.write(b)
        if (b == 10 && message().startsWith("Starting")) starting()
    }
    @Synchronized fun message() = plain(bytes.toString("UTF-8")).take(300)
}
