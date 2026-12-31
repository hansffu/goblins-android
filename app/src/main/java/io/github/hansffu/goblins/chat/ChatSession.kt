package io.github.hansffu.goblins.chat

import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.TerminalStatus
import io.github.hansffu.goblins.conversation.TerminalPage
import io.github.hansffu.goblins.domain.Connection
import io.github.hansffu.goblins.domain.ItemId
import io.github.hansffu.goblins.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first

/** A navigation entry owns its draft, forms and at most one PTY, including through rotation. */
internal class ChatSession(
    private val manager: ConnectionManager,
    private val page: TerminalPage,
    restored: Boolean,
) : ViewModel() {
    private val id = ItemId(page.entry, page.goblin)
    private var attempt: Job? = null
    private val draft = ChatDraft()
    var composer by mutableStateOf(TextFieldValue())
        private set
    val input get() = composer.text
    var screen by mutableStateOf(ChatView())
        private set
    var viewer by mutableStateOf<Viewer?>(null)
        private set
    var status by mutableStateOf(if (restored) TerminalStatus.Detached else TerminalStatus.Connecting)
        private set
    var target by mutableStateOf<TerminalTarget?>(null)
        private set
    var retryBusy by mutableStateOf(false)
        private set
    var connection = page.connection
        private set
    val answers = mutableStateMapOf<String, Answer>()

    fun edit(value: TextFieldValue) {
        if (value.text != draft.text) draft.edit(value.text)
        composer = value
    }

    fun edit(text: String) = edit(TextFieldValue(text, TextRange(text.length)))

    fun complete(command: SlashCommand) {
        if (command in screen.suggestions(input)) edit("/${command.name} ")
    }

    private fun live() = (manager.connections.value[id.entry] as? Connection.Live)
    private fun busy() = live()?.goblins?.singleOrNull { it.id == id }?.terminalAttached == true

    fun foreground(shown: Boolean) {
        if (shown) {
            if (status == TerminalStatus.Background) connect(returning = true)
            else if (attempt == null && status == TerminalStatus.Connecting)
                connect(expected = page.connection, takeover = page.takeover)
        } else if (status !in listOf(TerminalStatus.Cancelled, TerminalStatus.Taken, TerminalStatus.TakenWhileAway,
                TerminalStatus.Busy, TerminalStatus.Detached, TerminalStatus.Stopped, TerminalStatus.Restarted)) {
            release(TerminalStatus.Background)
        }
    }

    private fun disconnect() {
        viewer = null
        target = null
        screen = screen.copy(online = false, actions = emptySet())
    }

    private fun release(next: TerminalStatus) {
        retryBusy = false
        attempt?.cancel()
        disconnect()
        edit("")
        answers.clear()
        screen = ChatView()
        status = next
    }

    fun detach() = release(TerminalStatus.Cancelled)

    fun retry() {
        if (status == TerminalStatus.Lost || status == TerminalStatus.Detached) connect(retrying = true)
    }

    fun resolveRetry(takeover: Boolean) {
        if (!retryBusy) return
        retryBusy = false
        if (takeover) connect(expected = connection, takeover = true, retrying = true)
    }

    private fun connect(expected: Long? = null, takeover: Boolean = false, returning: Boolean = false,
                        retrying: Boolean = false) {
        val previous = attempt
        status = if (takeover) TerminalStatus.TakingOver else TerminalStatus.Connecting
        attempt = viewModelScope.launch {
            previous?.join()
            if (returning) withTimeoutOrNull(30_000) {
                manager.connections.first { it[id.entry] != Connection.Offline && it[id.entry] !is Connection.Connecting }
            }
            ensureActive()
            val endpoint = manager.terminal(id, page.instance, acp = true)
            if (endpoint == null || expected != null && endpoint.connectionId != expected) {
                val host = live()
                status = when {
                    host != null && host.instance != page.instance -> TerminalStatus.Restarted
                    host?.inactive?.any { it.id == id } == true -> TerminalStatus.Stopped
                    else -> TerminalStatus.Lost
                }
                return@launch
            }
            connection = endpoint.connectionId
            val owner = coroutineContext.job
            val released = CompletableDeferred<Unit>()
            val monitor = launch(start = CoroutineStart.UNDISPATCHED) {
                manager.connections.collect { map ->
                    val host = map[id.entry] as? Connection.Live
                    val row = host?.goblins?.find { it.id == id && it.acp }
                    status = when {
                        host != null && host.instance != page.instance -> TerminalStatus.Restarted
                        host?.inactive?.any { it.id == id } == true -> TerminalStatus.Stopped
                        host?.connectionId != connection || row == null -> TerminalStatus.Lost
                        else -> {
                            if (!row.terminalAttached) released.complete(Unit)
                            return@collect
                        }
                    }
                    disconnect()
                    owner.cancel()
                }
            }
            fun occupied(): TerminalStatus {
                // A retry has a transcript and may have an unacknowledged draft.
                // Resolve takeover here so cancelling never pops the entry.
                if (retrying) {
                    retryBusy = true
                    return TerminalStatus.Lost
                }
                return if (returning) TerminalStatus.TakenWhileAway else TerminalStatus.Busy
            }
            var opened = false
            try {
                ensureActive()
                if (takeover && busy()) {
                    try {
                        endpoint.detachConsumer { !released.isCompleted }
                    } catch (error: Exception) {
                        ensureActive()
                        if (busy() && !released.isCompleted) throw error
                    }
                    withTimeoutOrNull(5000) { released.await() }
                } else if (returning && busy()) withTimeoutOrNull(500) { released.await() }
                if (busy()) {
                    status = occupied()
                    return@launch
                }
                val writes = Channel<ByteArray>(Channel.UNLIMITED)
                val client = Viewer(draft, { writes.trySend(it) }) { update ->
                    if (owner.isActive && viewer != null && update.agent != null) {
                        screen = update
                        if (input != draft.text) edit(draft.text)
                        if (update.online) {
                            status = TerminalStatus.Live
                            target = endpoint
                            answers.keys.retainAll(update.agent.pending.map { it.id }.toSet())
                        }
                    }
                }
                viewer = client
                val exit = withContext(Dispatchers.IO) {
                    val channel = endpoint.attachChat()
                    opened = true
                    try {
                        ensureActive()
                        pump(channel, writes, client)
                        withContext(Dispatchers.Main) { disconnect() }
                    } catch (error: Exception) {
                        channel.abort()
                        throw error
                    }
                    channel.close()
                    channel.exitStatus
                }
                val attached = client.view.online
                val row = endpoint.readSession()
                status = when {
                    !attached && row.terminalAttached -> occupied()
                    attached && exit == 0 && (row.terminalDetached || row.terminalAttached) -> TerminalStatus.Taken
                    else -> TerminalStatus.Lost
                }
                if (status == TerminalStatus.Taken) release(status)
            } catch (_: IncompatibleViewer) {
                ensureActive()
                status = TerminalStatus.Unsupported
            } catch (_: Exception) {
                ensureActive()
                status = if (!opened && busy()) occupied() else TerminalStatus.Lost
            } finally {
                monitor.cancel()
                if (owner.isActive) disconnect()
            }
        }
    }

    private suspend fun pump(channel: TerminalChannel, writes: Channel<ByteArray>, client: Viewer) = coroutineScope {
        val writer = launch {
            for (bytes in writes) {
                ensureActive()
                channel.output.write(bytes)
                channel.output.flush()
            }
        }
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { if (!this@coroutineScope.isActive) channel.abort() }
        }
        try {
            val stream = channel.input.buffered()
            while (isActive) {
                val frame = runInterruptible { stream.viewerFrame() } ?: break
                withContext(Dispatchers.Main) { client.receive(frame) }
            }
        } finally {
            writer.cancel()
            guard.cancel()
        }
    }
}
