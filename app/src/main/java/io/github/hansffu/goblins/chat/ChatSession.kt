package io.github.hansffu.goblins.chat

import android.app.AlarmManager
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.ConnectionLifetime
import io.github.hansffu.goblins.TerminalStatus
import io.github.hansffu.goblins.conversation.TerminalPage
import io.github.hansffu.goblins.domain.Connection
import io.github.hansffu.goblins.domain.ItemId
import io.github.hansffu.goblins.sync.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first

private const val SCREEN_OFF_GRACE_MS = 5 * 60_000L

/** A navigation entry owns its draft, forms and at most one PTY, including through rotation. */
internal class ChatSession(
    private val manager: ConnectionManager,
    private val page: TerminalPage,
    restored: Boolean,
    private val alarms: AlarmManager? = null,
    private val lifetime: ConnectionLifetime? = null,
    private val elapsedTime: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
    private val id = ItemId(page.entry, page.goblin)
    private var attempt: Job? = null
    private var graceUntil: Long? = null
    private var expiry: Job? = null
    val draft = ChatDraft()
    val composer get() = draft.composer
    val input get() = draft.text
    private val uploads = Semaphore(1)
    private var picking = false
    var camera: File? = null
        private set
    var pickerError by mutableStateOf<String?>(null)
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

    fun edit(text: String) = draft.edit(text)

    fun startPicker(file: File? = null) {
        picking = true
        camera = file
        pickerError = null
    }

    fun finishPicker(): Boolean {
        val active = picking && graceUntil?.let { elapsedTime() >= it } != true
        picking = false
        camera = null
        return active
    }

    fun add(item: Attachment) {
        draft.files.add(item)
        upload(item)
    }

    fun upload(item: Attachment) {
        if (item !in draft.files || item.path != null || item.job?.isActive == true) return
        val endpoint = target
        if (endpoint == null) {
            item.error = "Reconnect"
            return
        }
        item.error = null
        item.progress = 0f
        item.job = viewModelScope.launch {
            try {
                uploads.withPermit {
                    val file = withContext(Dispatchers.IO) { checkNotNull(item.prepare).invoke() }
                    file.name?.let { item.label = it }
                    item.preview = file.preview
                    val path = endpoint.upload(file.bytes, file.extension) { sent ->
                        item.progress = sent.toFloat() / file.bytes.size
                    }
                    ensureActive()
                    item.path = path
                    item.camera?.delete()
                }
            } catch (error: Exception) {
                ensureActive()
                item.error = if (error is FileTooLarge) "Over 20 MB" else "Upload failed"
            }
        }
    }

    fun complete(command: SlashCommand) {
        if (command in screen.suggestions(input)) edit("/${command.name} ")
    }

    // Navigation also works on the last transcript while disconnected.
    fun open(child: String?) {
        screen = screen.copy(child = child)
        viewer?.open(child)
    }

    private fun live() = (manager.connections.value[id.entry] as? Connection.Live)
    private fun busy() = live()?.goblins?.singleOrNull { it.id == id }?.terminalAttached == true

    fun foreground(shown: Boolean, screenOff: Boolean = false) {
        if (!shown) {
            if ((screenOff || picking) && (status == TerminalStatus.Live || status == TerminalStatus.Connecting)) startGrace()
            else background()
            return
        }
        val deadline = graceUntil
        if (deadline != null && elapsedTime() >= deadline) background() else cancelExpiry()
        when {
            status == TerminalStatus.Background -> connect(returning = true)
            deadline != null && status == TerminalStatus.Lost -> connect(returning = true, retrying = true)
            attempt == null && status == TerminalStatus.Connecting ->
                connect(expected = page.connection, takeover = page.takeover)
        }
    }

    private fun startGrace() {
        if (graceUntil != null) return
        val deadline = elapsedTime() + SCREEN_OFF_GRACE_MS
        graceUntil = deadline
        expiry = viewModelScope.launch {
            // Handler delays pause in deep sleep. An elapsed alarm can wake us, and
            // foreground checks the same deadline if Android suspended the process.
            val wake = CompletableDeferred<Unit>()
            val alarm = AlarmManager.OnAlarmListener { wake.complete(Unit) }
            try {
                alarms?.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, "Chat", alarm, null)
                withTimeoutOrNull(deadline - elapsedTime()) { wake.await() }
            } finally {
                alarms?.cancel(alarm)
            }
            background()
        }
    }

    private fun cancelExpiry() {
        graceUntil = null
        expiry?.cancel()
        expiry = null
    }

    private fun background() {
        if (status !in listOf(TerminalStatus.Cancelled, TerminalStatus.Taken, TerminalStatus.TakenWhileAway,
                TerminalStatus.Busy, TerminalStatus.Detached, TerminalStatus.Stopped, TerminalStatus.Restarted)) {
            release(TerminalStatus.Background)
        }
    }

    private fun disconnect() {
        for (item in draft.files) if (item.path == null && item.error == null) {
            item.job?.cancel()
            item.error = "Disconnected"
        }
        viewer = null
        target = null
        screen = screen.copy(online = false, actions = emptySet())
    }

    private fun release(next: TerminalStatus) {
        cancelExpiry()
        retryBusy = false
        attempt?.cancel()
        disconnect()
        clearDraft()
        answers.clear()
        screen = ChatView()
        status = next
    }

    private fun clearDraft() {
        camera?.delete()
        finishPicker()
        pickerError = null
        draft.clear()
    }

    override fun onCleared() = clearDraft()

    fun detach() = release(TerminalStatus.Cancelled)

    fun retry() {
        if (status == TerminalStatus.Lost || status == TerminalStatus.Detached) connect(retrying = true)
    }

    fun resolveRetry(takeover: Boolean) {
        if (!retryBusy) return
        retryBusy = false
        if (takeover) connect(expected = connection, takeover = true, retrying = true)
    }

    private fun launchChat(block: suspend CoroutineScope.() -> Unit) = viewModelScope.launch {
        // Acquire while visible. Cancellation returns here only after the SSH channel closes.
        lifetime?.chat().use { block() }
    }

    private fun connect(expected: Long? = null, takeover: Boolean = false, returning: Boolean = false,
                        retrying: Boolean = false) {
        val previous = attempt
        status = if (takeover) TerminalStatus.TakingOver else TerminalStatus.Connecting
        attempt = launchChat {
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
                return@launchChat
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
                } else if (returning && busy()) withTimeoutOrNull(5000) { released.await() }
                // The subscription may still show our previous channel after it closed.
                if (busy() && (!returning || endpoint.readSession().terminalAttached)) {
                    status = occupied()
                    return@launchChat
                }
                val writes = Channel<ByteArray>(Channel.UNLIMITED)
                val client = Viewer(draft, { writes.trySend(it) }, screen.child) { update ->
                    if (owner.isActive && viewer != null && update.agent != null) {
                        screen = update
                        if (update.online) {
                            status = TerminalStatus.Live
                            target = endpoint
                            answers.keys.retainAll(update.agent.pending.map { it.id }.toSet())
                        }
                    }
                }
                var exit = stream(endpoint, writes, client)
                var row = endpoint.readSession()
                if (returning && exit == null && !row.terminalAttached) {
                    // The old onAttach client may still be exiting after attached clears.
                    // Retry only an empty stream, before ready or any viewer request.
                    for (check in 1..5) {
                        if (row.terminalDetached || row.terminalAttached) break
                        delay(250)
                        row = endpoint.readSession()
                    }
                    if (!row.terminalAttached) {
                        exit = stream(endpoint, writes, client)
                        row = endpoint.readSession()
                    }
                }
                val attached = client.view.online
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
                status = TerminalStatus.Lost
            } finally {
                monitor.cancel()
                if (owner.isActive) disconnect()
            }
        }
    }

    // A null exit denotes a refusal before the first frame.
    private suspend fun stream(endpoint: TerminalTarget, writes: Channel<ByteArray>, client: Viewer): Int? {
        viewer = client
        return withContext(Dispatchers.IO) {
            val channel = endpoint.attachChat()
            val received: Boolean
            try {
                ensureActive()
                received = pump(channel, writes, client)
                withContext(Dispatchers.Main) { disconnect() }
            } catch (error: Exception) {
                channel.abort()
                throw error
            }
            channel.close()
            if (received) channel.exitStatus else null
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
            var received = false
            while (isActive) {
                val frame = runInterruptible { stream.viewerFrame() } ?: break
                withContext(Dispatchers.Main) { client.receive(frame) }
                received = true
            }
            received
        } finally {
            writer.cancel()
            guard.cancel()
        }
    }
}
