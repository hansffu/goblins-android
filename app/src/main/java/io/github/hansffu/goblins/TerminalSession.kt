package io.github.hansffu.goblins

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.Connection
import io.github.hansffu.goblins.domain.ItemId
import io.github.hansffu.goblins.sync.*
import io.github.hansffu.goblins.ui.components.plain
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

internal enum class TerminalStatus { Connecting, Starting, Live, Busy, Detached, Stopped, Lost, Restarted, Unsupported, Failed }

/** Owned by the navigation entry so rotation changes geometry without a second attach. */
internal class TerminalSession(
    private val manager: ConnectionManager,
    private val id: ItemId,
    private val instance: String,
    restored: Boolean,
) : ViewModel() {
    private val dimensions = MutableStateFlow<GridSize?>(null)
    private val image = MutableStateFlow<TerminalFrame?>(null)
    private val state = MutableStateFlow(if (restored) TerminalStatus.Detached else TerminalStatus.Connecting)
    private val diagnostic = MutableStateFlow<String?>(null)
    val frame = image.asStateFlow()
    val status = state.asStateFlow()
    val error = diagnostic.asStateFlow()
    private var attempt: Job? = null
    private var background: Job? = null
    private var commands: Channel<Event>? = null

    private sealed interface Event {
        class Feed(val bytes: ByteArray) : Event
        class Scroll(val lines: Int) : Event
        class Input(val encode: (NativeTerminal) -> ByteArray) : Event
        class Resize(val size: GridSize) : Event
        data object Draw : Event
        data object End : Event
    }

    fun size(cols: Int, rows: Int) {
        dimensions.value = GridSize(cols.coerceIn(1, 1000), rows.coerceIn(1, 1000))
        if (attempt == null && state.value == TerminalStatus.Connecting) reattach()
    }

    fun text(text: String) = submit(Event.Input { text.encodeToByteArray() })
    fun key(name: String, ctrl: Boolean = false) = submit(Event.Input { it.key(name, ctrl) })
    fun paste(text: String) = submit(Event.Input { it.paste(text) })
    fun scroll(lines: Int) = submit(Event.Scroll(lines))

    private fun submit(event: Event) {
        if (state.value != TerminalStatus.Live) return
        if (commands?.trySend(event)?.isFailure == true && event is Event.Input) {
            detach()
            diagnostic.value = "Input queue full. Check the last input before retrying."
            state.value = TerminalStatus.Failed
        }
    }

    fun foreground(visible: Boolean) {
        background?.cancel()
        if (!visible) background = viewModelScope.launch {
            delay(30_000)
            detach()
        }
    }

    fun detach() {
        commands = null
        attempt?.cancel()
        if (state.value in listOf(TerminalStatus.Connecting, TerminalStatus.Starting, TerminalStatus.Live))
            state.value = TerminalStatus.Detached
    }

    private fun live() = (manager.connections.value[id.entry] as? Connection.Live)?.takeIf { it.instance == instance }
    private fun busy() = live()?.goblins?.any { it.id == id && it.terminalAttached } == true

    init {
        viewModelScope.launch {
            manager.connections.collect { connections ->
                val host = connections[id.entry] as? Connection.Live ?: return@collect
                when {
                    host.instance != instance -> state.value = TerminalStatus.Restarted
                    host.inactive.any { it.id == id } -> state.value = TerminalStatus.Stopped
                    else -> return@collect
                }
                attempt?.cancel()
            }
        }
    }

    fun reattach() {
        val size = dimensions.value ?: return
        val previous = attempt
        if (previous?.isActive == true) {
            if (commands != null) return
            previous.cancel()
        }
        diagnostic.value = null
        image.value = null
        state.value = TerminalStatus.Connecting
        attempt = viewModelScope.launch {
            previous?.join()
            val target = manager.terminal(id, instance)
            if (target == null || busy()) {
                state.value = when {
                    busy() -> TerminalStatus.Busy
                    live() == null -> TerminalStatus.Lost
                    else -> TerminalStatus.Failed
                }
                return@launch
            }
            val owner = currentCoroutineContext().job
            val monitor = launch {
                var attached = false
                manager.connections.collect { map ->
                    val host = map[id.entry] as? Connection.Live
                    val row = host?.goblins?.find { it.id == id }
                    when {
                        host?.connectionId != target.connectionId || row == null -> {
                            if (state.value !in listOf(TerminalStatus.Restarted, TerminalStatus.Stopped))
                                state.value = TerminalStatus.Lost
                        }
                        row.terminalAttached -> { attached = true; return@collect }
                        !attached || state.value != TerminalStatus.Live -> return@collect
                        else -> state.value = TerminalStatus.Detached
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
                state.value = if (closed == 0) TerminalStatus.Detached else TerminalStatus.Lost
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                val message = stderr.message()
                diagnostic.value = message.ifEmpty { null }
                state.value = when {
                    live()?.connectionId != target.connectionId -> TerminalStatus.Lost
                    live()?.inactive?.any { it.id == id } == true -> TerminalStatus.Stopped
                    failure is IllegalArgumentException -> TerminalStatus.Unsupported
                    state.value == TerminalStatus.Live -> TerminalStatus.Lost
                    busy() || message.contains("already attached", ignoreCase = true) -> TerminalStatus.Busy
                    else -> TerminalStatus.Failed
                }
            } finally {
                monitor.cancel()
                events.cancel()
                if (commands === events) commands = null
            }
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
                    target.resize(size)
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
                state.value = if (channel.exitStatus == 0) TerminalStatus.Detached else TerminalStatus.Lost
                commands = null
            }
            events.send(Event.End)
        }
        var redraw: Job? = null
        fun send(bytes: ByteArray) {
            if (ended.get() || bytes.isEmpty()) return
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
