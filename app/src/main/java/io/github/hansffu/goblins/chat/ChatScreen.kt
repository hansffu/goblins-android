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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.TerminalStatus
import io.github.hansffu.goblins.conversation.MainTakeover
import io.github.hansffu.goblins.conversation.MoreMenu
import io.github.hansffu.goblins.conversation.MessageComposer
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
    fun back() {
        if (expanded) showAll = false else session.detach()
    }
    fun pick(command: SlashCommand) {
        session.complete(command)
        showAll = false
    }
    BackHandler { back() }
    if (session.retryBusy) MainTakeover(name, "Chat", { session.resolveRetry(false) }) { session.resolveRetry(true) }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        ChatHeader(name, host, session, ::back)
        HorizontalDivider()
        // Measure the composer and suggestion row first. The list can only
        // consume space left above them, even while the IME is resizing.
        Column(Modifier.weight(1f)) {
            Transcript(name, session, Modifier.weight(1f))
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
            if (expanded) CommandList(matches, ::pick)
            else if (paused || !agent?.queue.isNullOrEmpty()) QueueBox(view, client)
        }
        HorizontalDivider()
        if (matches.isNotEmpty()) CommandRow(matches.first(), expanded, ::pick) { showAll = !expanded }
        MessageComposer(view.enabled && session.input.isNotBlank(), { client?.submit() }) { field, lines ->
            OutlinedTextField(session.composer, session::edit, field,
                placeholder = { Label("Message $name", muted) }, maxLines = lines)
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
private fun QueueBox(view: ChatView, client: Viewer?) {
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
                    Label(entry.text, modifier = Modifier.weight(1f))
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

@Composable
private fun Transcript(name: String, session: ChatSession, modifier: Modifier) {
    val view = session.screen
    val client = session.viewer
    val pending = view.agent?.pending.orEmpty()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var follow by rememberSaveable { mutableStateOf(true) }
    val scroll = remember {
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
    val top by remember { derivedStateOf { list.firstVisibleItemIndex == 0 } }
    LaunchedEffect(top, follow, view.cursor, view.online) {
        if (!follow && top && view.online) client?.history()
    }
    var full by remember { mutableStateOf<Inspection?>(null) }
    val expand: (Inspection) -> Unit = { full = it }
    val offscreen by remember(pending) {
        derivedStateOf { pending.firstOrNull { item -> list.layoutInfo.visibleItemsInfo.none { it.key == "pending:${item.id}" } } }
    }
    Box(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxSize().nestedScroll(scroll), state = list,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (view.cursor != null) item("history") {
                TextButton({ follow = false; client?.history() }, enabled = view.online && "" !in view.loading) {
                    Text("↑ Older turns")
                }
            }
            items(view.turns, key = { "turn:${it.id}" }) { turn ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (turn.kind == "activity") {
                        DisposableEffect(client, turn.id, view.generation) {
                            client?.visible(turn.id, true)
                            onDispose { client?.visible(turn.id, false) }
                        }
                        val group = view.groups[turn.id]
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
                                            key(earlier.id) { TurnBody(earlier, name, session, expand) }
                                        }
                                    }
                                }
                            }
                            group.latest?.let { key(it.id) { TurnBody(it, name, session, expand) } }
                        } else Spacer(Modifier.height(1.dp))
                    } else TurnBody(turn, name, session, expand)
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
                        list.scrollToItem((if (view.cursor == null) 0 else 1) + view.turns.size + pending.indexOf(hidden))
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

@Composable
private fun TurnBody(turn: Turn, name: String, session: ChatSession, expand: (Inspection) -> Unit) {
    val view = session.screen
    if (turn.before != null) TextButton({ session.viewer?.blocks(turn.id) }, enabled = view.online) {
        Text("↑ Earlier blocks")
    }
    for (preview in turn.blocks) key(preview.id) {
        val block = view.display(preview)
        when (preview.kind) {
            "user" -> if (turn.parent == null && turn.kind == "human") {
                Row(Modifier.fillMaxWidth().padding(start = 48.dp), horizontalArrangement = Arrangement.End) {
                    Text(readable(block.text), Modifier.background(greenTint, RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp))
                        .padding(12.dp).semantics { stateDescription = "You" })
                }
            }
            "assistant" -> Column(Modifier.fillMaxWidth().semantics { stateDescription = "From $name" },
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ChatMarkdown(block.text, session.target, expand)
            }
            "tool", "thought", "plan", "subagent" -> {
                val open = preview.id in view.expanded
                val label = preview.title ?: preview.category ?: preview.kind
                val status = when (preview.status) {
                    "completed" -> "Worked"
                    "failed" -> "Failed"
                    else -> if (turn.active) "Running" else "Worked"
                }
                Column(Modifier.fillMaxWidth()) {
                    Label((if (open) "▾ " else "▸ ") + "$status · $label", muted, 14,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = view.online) {
                            session.viewer?.toggle(preview.id)
                        }.padding(vertical = 12.dp))
                    if (open) ToolDetails(block, expand)
                }
            }
            else -> Text(readable(block.text))
        }
    }
}
