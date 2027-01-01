package io.github.hansffu.goblins.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.TerminalStatus
import io.github.hansffu.goblins.conversation.MainTakeover
import io.github.hansffu.goblins.conversation.MoreMenu
import io.github.hansffu.goblins.ui.components.Label
import io.github.hansffu.goblins.ui.components.plain
import io.github.hansffu.goblins.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun ChatScreen(name: String, host: String, session: ChatSession) {
    val view = session.screen
    val client = session.viewer
    val agent = view.agent
    val matches = remember(view.online, agent?.commands, session.input) { view.suggestions(session.input) }
    var showAll by rememberSaveable(matches.isNotEmpty()) { mutableStateOf(false) }
    val expanded = showAll && matches.isNotEmpty()
    // Kept here because the command list temporarily replaces the bar.
    val runningOpen = rememberSaveable { mutableStateOf(false) }
    fun back() {
        if (expanded) showAll = false else session.detach()
    }
    fun pick(command: SlashCommand) {
        session.complete(command)
        showAll = false
    }
    BackHandler { back() }
    if (session.retryBusy) MainTakeover(name, "Chat", { session.resolveRetry(false) }) { session.resolveRetry(true) }
    // Keep the parent's reading position while a subagent fills the screen.
    val saved = rememberSaveableStateHolder()
    val child = agent?.subagents?.find { it.sessionId == view.child }
    if (child != null) {
        key(child.sessionId) { SubagentScreen(child, name, session) }
        return
    }
    saved.SaveableStateProvider("chat") { Column(Modifier.fillMaxSize()
        .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        ChatHeader(name, host, session, ::back)
        HorizontalDivider()
        // Measure the composer and suggestion row first. The list can only
        // consume space left above them, even while the IME is resizing.
        Column(Modifier.weight(1f)) {
            Transcript(name, session, Modifier.weight(1f))
            // Everything below the line belongs to the message area, down to the screen edge.
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().background(panel)) {
                ChatNotices(session)
                if (expanded) CommandList(matches, ::pick)
                else {
                    if (agent?.status == "paused" || !agent?.queue.isNullOrEmpty()) QueueBox(session)
                    RunningSubagents(session, runningOpen)
                }
            }
        }
        Column(Modifier.background(panel).windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom))) {
            if (matches.isNotEmpty()) CommandRow(matches.first(), expanded, ::pick) { showAll = !expanded }
            ChatComposer(name, session)
        }
    } }
}

@Composable
internal fun ChatNotices(session: ChatSession) {
    val view = session.screen
    val client = session.viewer
    val agent = view.agent
    val warning = when (session.status) {
        TerminalStatus.Stopped -> "This Goblin stopped."
        TerminalStatus.Restarted -> "The server restarted. Open the Goblin again."
        TerminalStatus.Unsupported -> "Chat requires viewer version 1."
        TerminalStatus.Lost -> "Connection lost. Check the chat and queue before retrying."
        TerminalStatus.Detached -> "Detached"
        else -> null
    }
    if (warning != null) Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(warning, Modifier.weight(1f), color = amber)
        if (session.status == TerminalStatus.Lost || session.status == TerminalStatus.Detached)
            TextButton(session::retry) { Text("Reattach") }
    }
    val paused = agent?.status == "paused"
    val notice = if (paused) view.error?.takeUnless { it == agent?.error } else view.error ?: agent?.error
    if (notice != null) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(plain(notice), Modifier.weight(1f).heightIn(max = 80.dp)
                .verticalScroll(rememberScrollState()), color = amber)
            if (view.error != null) IconButton({ client?.dismiss() }) { Icon(Icons.Default.Close, "Dismiss error") }
        }
    }
}

@Composable
private fun ChatHeader(name: String, host: String, session: ChatSession, back: () -> Unit) {
    val view = session.screen
    val agent = view.agent
    val waiting = agent?.pending.orEmpty()
    val status = when {
        session.status == TerminalStatus.TakingOver -> "taking over"
        session.status == TerminalStatus.Lost -> "disconnected"
        session.status == TerminalStatus.Live && !view.online -> "refreshing"
        session.status != TerminalStatus.Live -> session.status.name.lowercase()
        waiting.any { it.form == null } -> "waiting for approval"
        waiting.any { it.form?.blocking == true } || waiting.isNotEmpty() && agent?.status == "idle" -> "waiting for input"
        agent?.status in listOf("idle", "starting", "working", "paused") -> agent!!.status
        else -> "read only"
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Column(Modifier.weight(1f)) {
            Label(name, size = 17, bold = true)
            Label("$status · $host", if (waiting.isEmpty()) muted else amber, 13)
        }
        if (view.online && agent?.status == "working")
            OutlinedButton({ session.viewer?.interrupt() }, enabled = view.canInterrupt, border = BorderStroke(1.dp, palette.error),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.error),
                contentPadding = PaddingValues(horizontal = 12.dp)) { Text("■ Interrupt") }
        var selected by remember { mutableStateOf<String?>(null) }
        val controls = agent?.controls.orEmpty()
        MoreMenu { close ->
            controls.forEach { control ->
                val value = control.options.find { it.id == control.value }?.label ?: control.value
                DropdownMenuItem({ Label("${control.label} · $value") }, { selected = control.id; close() },
                    enabled = view.enabled && control.supported)
            }
            DropdownMenuItem({ Text("Detach") }, { close(); session.detach() })
        }
        controls.find { it.id == selected }?.let { control ->
            AlertDialog(onDismissRequest = { selected = null }, title = { Text(plain(control.label)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        control.options.forEach { option ->
                            Row(Modifier.fillMaxWidth().clickable(enabled = view.enabled) {
                                selected = null
                                session.viewer?.configure(control, option.id)
                            }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RadioButton(control.value == option.id, null)
                                Text(plain(option.label))
                            }
                        }
                    }
                }, confirmButton = { TextButton({ selected = null }) { Text("Cancel") } })
        }
    }
}

@Composable
internal fun QueueBox(session: ChatSession) {
    val view = session.screen
    val client = session.viewer
    val agent = view.agent ?: return
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).background(panel, shape)
        .border(1.dp, line, shape).padding(horizontal = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (agent.status == "paused") {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Label("Paused · ${agent.queue.size} queued", amber, 14)
                    agent.error?.let(::plain)?.takeIf { it.isNotEmpty() }?.let { reason ->
                        Text(reason, Modifier.heightIn(max = 80.dp).verticalScroll(rememberScrollState()))
                    }
                }
                TextButton({ client?.resume() }, enabled = view.enabled) { Text("Continue") }
            } else {
                Label("Queued · ${agent.queue.size}", muted, 14, modifier = Modifier.weight(1f))
                TextButton({ client?.steer() }, enabled = view.enabled) { Text("Send all now") }
            }
        }
        LazyColumn(Modifier.heightIn(max = 112.dp)) {
            items(agent.queue, key = { it.id }) { entry ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { QueuePreview(entry.text, session.target) }
                    IconButton({ client?.remove(entry, true) }, enabled = view.enabled) {
                        Icon(Icons.Default.Edit, "Edit queued message", tint = muted)
                    }
                    IconButton({ client?.remove(entry, false) }, enabled = view.enabled) {
                        Icon(Icons.Default.Close, "Remove queued message", tint = muted)
                    }
                }
            }
        }
    }
}

/** Follow new content until the reader scrolls up, and again once they reach the end. */
@Composable
internal fun followEnd(list: LazyListState, following: MutableState<Boolean>): NestedScrollConnection {
    var follow by following
    val scroll = remember(list) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0) follow = false
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y < 0 && !list.canScrollForward) follow = true
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(follow) {
        if (follow) snapshotFlow { list.layoutInfo }.collect { info ->
            if (info.totalItemsCount > 0 && list.canScrollForward && !list.isScrollInProgress)
                list.scrollToItem(info.totalItemsCount - 1)
        }
    }
    return scroll
}

@Composable
private fun Transcript(name: String, session: ChatSession, modifier: Modifier) {
    val view = session.screen
    val client = session.viewer
    val pending = view.agent?.pending.orEmpty()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val following = rememberSaveable { mutableStateOf(true) }
    var follow by following
    val scroll = followEnd(list, following)
    // Start fetching before the reader hits the header. Observe the measured
    // viewport so a cursor change alone cannot trigger another page request.
    LaunchedEffect(client, follow, view.online) {
        if (!follow && view.online) snapshotFlow { list.firstVisibleItemIndex <= 1 }
            .collect { nearTop -> if (nearTop) client?.history() }
    }
    val history = remember(client, view.generation) { HistoryAnchor() }
    val turns = remember(view.turns, view.agent?.subagents) { view.turns.map(view::shown) }
    val page = history.display(list, turns, view.cursor, follow)
    val rows = page.rows
    var full by remember { mutableStateOf<Inspection?>(null) }
    val expand: (Inspection) -> Unit = { full = it }
    val offscreen by remember(pending) {
        derivedStateOf { pending.firstOrNull { item -> list.layoutInfo.visibleItemsInfo.none { it.key == "pending:${item.id}" } } }
    }
    Box(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxSize().nestedScroll(scroll), state = list,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (page.cursor != null) item("history") {
                TextButton({ follow = false; client?.history() }, enabled = view.online && "" !in view.loading) {
                    Text("↑ Older turns")
                }
            }
            items(rows, key = { it.key }) { row ->
                val turn = row.turn
                when {
                    row.work.isNotEmpty() -> ToolWork(row, session, expand) { follow = false }
                    row.block != null -> ChatBlock(row.block, turn, name, session, expand)
                    turn.kind != "activity" -> EarlierBlocks(turn, session)
                    else -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DisposableEffect(client, turn.id, view.generation) {
                            client?.visible(turn.id, true)
                            onDispose { client?.visible(turn.id, false) }
                        }
                        val group = view.groups[turn.id]?.let { it.copy(turns = it.turns.map(view::shown)) }
                        if (group != null) {
                            val open = turn.id in view.expanded
                            if (group.earlier.isNotEmpty() || group.cursor != null) {
                                Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(14.dp)).padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton({ follow = false; client?.toggle(turn.id) }, enabled = view.online) {
                                        Text(if (open) "▾ Earlier background work" else "▸ Earlier background work", color = muted)
                                    }
                                    if (open) {
                                        if (group.cursor != null) TextButton({ client?.older(turn.id) },
                                            enabled = view.online && turn.id !in view.loading) { Text("↑ Older activity") }
                                        group.earlier.forEach { earlier ->
                                            key(earlier.id) { TurnBody(earlier, name, session, expand) { follow = false } }
                                        }
                                    }
                                }
                            }
                            group.latest?.let { key(it.id) { TurnBody(it, name, session, expand) { follow = false } } }
                        } else Spacer(Modifier.height(64.dp))
                    }
                }
            }
            items(pending, key = { "pending:${it.id}" }) { item -> DecisionCard(item, session, expand) }
            item("end") { Spacer(Modifier.height(1.dp)) }
        }
        val hidden = offscreen
        if (hidden != null || !follow) {
            FilledTonalButton({
                if (hidden == null) follow = true else {
                    follow = false
                    scope.launch {
                        list.scrollToItem((if (page.cursor == null) 0 else 1) + rows.size + pending.indexOf(hidden))
                    }
                }
            }, Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
                Text(when {
                    hidden == null -> "↓ Latest"
                    hidden.form == null -> "! Permission"
                    else -> "? Question"
                })
            }
        }
    }
    full?.let { InspectionDialog(it, pending.isNotEmpty()) { full = null } }
}

// One scrolling anchor per block. Loading a long reply above a tool or
// another reply in the same turn must not displace the visible block.
internal data class TranscriptRow(val key: String, val turn: Turn, val block: Block? = null,
                                val work: List<Block> = emptyList(), val ranges: List<TextRange> = emptyList())

internal fun transcriptRows(turns: List<Turn>) = buildList {
    for (turn in turns) {
        if (turn.kind == "activity") add(TranscriptRow("activity:${turn.id}", turn))
        else {
            if (turn.before != null) add(TranscriptRow("earlier:${turn.id}", turn))
            addAll(turn.rows())
        }
    }
}

// The history button keeps its key across pages. Anchoring to it would
// jump to the oldest item just inserted, potentially loading every page.
internal class HistoryAnchor {
    class Displayed(val rows: List<TranscriptRow>, val cursor: String?)
    private var displayed: Displayed? = null

    @Composable
    fun display(list: LazyListState, turns: List<Turn>, cursor: String?, follow: Boolean): Displayed {
        val next = remember(turns, cursor) { Displayed(transcriptRows(turns), cursor) }
        val old = displayed
        val prepend = !follow && old?.cursor != null && old.cursor != cursor &&
            old.rows.firstOrNull()?.key != next.rows.firstOrNull()?.key
        // requestScrollToItem cancels a drag or fling. Keep the previous page
        // until the gesture finishes, then anchor at the final reading position.
        if (prepend && list.isScrollInProgress) return checkNotNull(old)
        SideEffect {
            if (prepend) {
                val anchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key != "history" }
                if (anchor != null) {
                    val index = next.rows.indexOfFirst { it.key == anchor.key }
                    if (index >= 0) list.requestScrollToItem(index + (if (cursor == null) 0 else 1), -anchor.offset)
                }
            }
            displayed = next
        }
        return next
    }
}

@Composable
private fun EarlierBlocks(turn: Turn, session: ChatSession) {
    TextButton({ session.viewer?.blocks(turn.id) }, enabled = session.screen.online) {
        Text("↑ Earlier blocks")
    }
}

@Composable
private fun TurnBody(turn: Turn, name: String, session: ChatSession, expand: (Inspection) -> Unit, pause: () -> Unit) {
    if (turn.before != null) EarlierBlocks(turn, session)
    for (row in turn.rows()) key(row.key) {
        if (row.work.isNotEmpty()) ToolWork(row, session, expand, pause)
        else ChatBlock(checkNotNull(row.block), turn, name, session, expand)
    }
}

@Composable
private fun ChatBlock(preview: Block, turn: Turn, name: String, session: ChatSession, expand: (Inspection) -> Unit) {
    val view = session.screen
    val block = view.display(preview)
    when (preview.kind) {
        "user" -> if (turn.parent == null && turn.kind == "human") {
            Row(Modifier.fillMaxWidth().padding(start = 48.dp), horizontalArrangement = Arrangement.End) {
                Box(Modifier.background(greenTint, RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp))
                    .padding(12.dp).semantics { stateDescription = "You" }) {
                    SentMessage(block.text, session.target, expand)
                }
            }
        }
        "assistant" -> Column(Modifier.fillMaxWidth().semantics { stateDescription = "From $name" },
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ChatMarkdown(block.text, session.target, expand)
        }
        else -> Text(readable(block.text))
    }
}
