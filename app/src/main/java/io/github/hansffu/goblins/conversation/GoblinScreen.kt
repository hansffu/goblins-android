@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package io.github.hansffu.goblins.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.inbox.age
import io.github.hansffu.goblins.raids.ActivityPage
import io.github.hansffu.goblins.raids.RaidPage
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*

internal val Goblin.attachmentLabel get() = if (acp) "Chat" else "Terminal"

internal fun HostOverview.identity(id: ItemId) = goblins[id] ?: live?.inactive?.find { it.id == id }

@Composable
internal fun MoreMenu(content: @Composable (dismiss: () -> Unit) -> Unit) {
    var more by remember { mutableStateOf(false) }
    Box {
        IconButton({ more = true }) { Icon(Icons.Default.MoreVert, "More") }
        DropdownMenu(more, { more = false }) { content { more = false } }
    }
}

@Composable
internal fun Confirm(title: String, body: String, action: String, dismiss: () -> Unit, apply: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) },
        text = { Text(body, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton({ dismiss(); apply() }) {
            Text(action, color = if (action == "Stop") palette.error else lime)
        } }, dismissButton = { TextButton(dismiss) { Text("Cancel") } })
}

@Composable
internal fun MainTakeover(name: String, noun: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        icon = { Icon(painterResource(R.drawable.notice_command), null, tint = lime) },
        title = { Text("$noun is open somewhere else") },
        text = { Text("Detach ${plain(name)}'s $noun there and open it here? It opens as soon as it's free.") },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
        confirmButton = { Button(confirm) { Text("Detach and open") } },
    )
}

@Composable
internal fun GoblinScreen(
    state: Overview, back: () -> Unit, route: Profile, model: ConversationViewModel,
    onRaidPage: (RaidPage) -> Unit, onNewThread: (NewThread) -> Unit, onThreadPage: (ThreadPage) -> Unit,
    onActivityPage: (ActivityPage) -> Unit, onTerminal: (TerminalPage) -> Unit,
    busy: Long? = null, notice: String? = null, clearResult: () -> Unit = {},
) {
    val ui by model.uiState.collectAsStateWithLifecycle()
    val unconfirmed by model.unconfirmed.collectAsStateWithLifecycle()
    val host = state.host(route.entry, route.instance)
    val g = host?.identity(ItemId(route.entry, route.goblin))
    if (g == null) return Page(back, "Goblin") { Unavailable() }
    val running = g.id in host.goblins
    val live = checkNotNull(host.live)
    val connection = live.connectionId
    fun openTerminal(takeover: Boolean) {
        onTerminal(TerminalPage(route.entry, route.instance, route.goblin, connection, takeover, acp = g.acp))
    }
    var ask by remember(route, connection, running) { mutableStateOf(false) }
    val snackbar = remember(route) { SnackbarHostState() }
    LaunchedEffect(busy, notice) {
        if (busy != null) {
            ask = running && busy == connection
            clearResult()
        }
        if (notice != null) {
            snackbar.showSnackbar(notice)
            clearResult()
        }
    }
    if (ask) MainTakeover(g.agentName, g.attachmentLabel, { ask = false }) {
        ask = false
        openTerminal(true)
    }
    val threads = Threads(host, g)
    val mailbox = live.mailbox
    var direct by rememberSaveable(route) { mutableStateOf(false) }
    // Direct messages sent from here start no conversation of their own on the phone.
    // While the sheet is delivering, its own message is outstanding but not yet unconfirmed.
    val pendingDirect = if (ui.sheets[route] is DirectSheet.Sending) emptyList() else unconfirmed.values.filter {
        it.direct && it.goblin == g.id && it.target == null && (it.instance == null || it.instance == route.instance)
    }
    // A late refusal from Check again comes back in the sheet, with the text.
    LaunchedEffect(ui.sheets[route]) { if (ui.sheets[route] is DirectSheet.Refused) direct = true }
    fun terminal() { if (g.terminalAttached) ask = true else openTerminal(false) }
    if (direct && running) DirectSheet(g, ui.sheets[route],
        recent = live.conversations.filter { it.goblin == g.id }.flatMap { it.messages }
            .filter { it.direct && it.fromHuman }.sortedByDescending { it.createdAt }
            .map { it.body }.distinct().take(3),
        pending = pendingDirect, checking = ui.checking,
        openTerminal = { direct = false; model.closeSheet(route); terminal() },
        send = { model.sendDirect(route, it) }, check = model::checkDirect, dismissPending = model::dismissDirect,
        close = { direct = false; model.closeSheet(route) })
    var confirm by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    if (confirm) Confirm("Stop ${plain(g.agentName)}?",
        "It runs on ${host.entry.label}. Its conversations stay readable while the Server keeps them.",
        "Stop", { confirm = false }) { model.change(route) }
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(palette.background), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Box(Modifier.weight(1f)) {
                    if (scroll.value > with(LocalDensity.current) { 52.dp.roundToPx() })
                        Label(g.agentName, size = 18, bold = true)
                }
                if (running || g.phase == SessionPhase.STOPPING || g.raid != null) MoreMenu { close ->
                    g.raid?.let { raid ->
                        DropdownMenuItem({ Text("Open Raid") }, { close(); onRaidPage(RaidPage(route.entry, route.instance, raid.id.remote)) })
                    }
                    if (running || g.phase == SessionPhase.STOPPING) DropdownMenuItem({ Text("Stop", color = palette.error) },
                        { close(); confirm = true }, enabled = running && route !in ui.changing)
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f).clipToBounds().verticalScroll(scroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(plain(g.agentName), Modifier.align(Alignment.CenterVertically).semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Box(Modifier.align(Alignment.CenterVertically)) {
                        when {
                            running && g.activity == Activity.WAITING -> Tag("waiting for input", amber, goldTint)
                            running -> Tag(g.activity?.name?.lowercase() ?: "running", g.activity.tint)
                            else -> ChatActivity(g)
                        }
                    }
                }
                ChatContext(g, host.entry.label)
                Label(listOfNotNull(g.role, g.configuration).joinToString(" · "), muted)
                ui.notices[route]?.let { Text(it, Modifier.align(Alignment.CenterHorizontally), color = muted) }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton({ terminal() },
                        Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight(), enabled = running,
                        shape = MaterialTheme.shapes.large, contentPadding = PaddingValues(6.dp),
                        border = BorderStroke(1.dp, if (running) lime else line)) {
                        Icon(painterResource(R.drawable.notice_command), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(g.attachmentLabel)
                    }
                    OutlinedButton({
                        if (ui.sheets[route] == DirectSheet.Taken) model.closeSheet(route)
                        direct = true
                    }, Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight(), enabled = running,
                        shape = MaterialTheme.shapes.large, contentPadding = PaddingValues(6.dp),
                        border = BorderStroke(1.dp, if (running) violet.copy(alpha = .6f) else line),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = violet)) {
                        Icon(painterResource(R.drawable.direct), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Direct")
                    }
                }
                pendingDirect.forEach {
                    PendingDirect(g.agentName, it, it.operation in ui.checking, if (running) ::terminal else null,
                        model::checkDirect, model::dismissDirect, g.acp)
                }
                Row(Modifier.fillMaxWidth()) {
                    Button({ onNewThread(NewThread(route.entry, route.instance, route.goblin)) },
                        Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = running,
                        shape = MaterialTheme.shapes.large, contentPadding = PaddingValues(6.dp)) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New conversation")
                    }
                }
                if (mailbox == MailboxFreshness.LOADING) Text("Updating conversations…", color = muted)
                Label("OPEN · ${threads.open.size}", muted, 13, true, Modifier.semantics { heading() })
                if (threads.open.isEmpty() && mailbox != MailboxFreshness.LOADING) Text("No open conversations", color = muted)
                Panel {
                    threads.open.forEachIndexed { index, thread ->
                        if (index > 0) HorizontalDivider()
                        ThreadRow(thread, g, threads.owes(thread)) { onThreadPage(route.thread(thread.id.remote)) }
                    }
                }
                if (running) key(route, connection) {
                    SharedTerminalSection(g, route, connection, model, onTerminal)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("RESOLVED · ${threads.resolved.size}", muted, 13, true, Modifier.weight(1f).semantics { heading() })
                    if (threads.resolved.isNotEmpty()) TextButton({ expanded = !expanded }) { Text(if (expanded) "Hide" else "Show") }
                }
                if (expanded) threads.resolved.forEach { thread ->
                    Panel {
                        ThreadRow(thread, g, false) { onThreadPage(route.thread(thread.id.remote)) }
                        if (running) OutlinedButton({ model.change(route, thread) }, Modifier.align(Alignment.End).padding(end = 12.dp),
                            enabled = running && route !in ui.changing) { Text("Reopen") }
                    }
                }
                g.raid?.let {
                    TextButton({ onActivityPage(ActivityPage(route.entry, route.instance, it.id.remote, route.goblin)) }) {
                        Text("Messages with other Raid members are under ${plain(it.name)} › Activity")
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun ThreadRow(thread: Conversation, g: Goblin, owed: Boolean, onClick: () -> Unit) {
    Link(onClick, if (owed) goldTint else panel) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val last = thread.latest
            val large = LocalDensity.current.fontScale > 1.3f
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (thread.status == "resolved") Icon(Icons.Default.Check, "Resolved", tint = muted)
                Text(plain(thread.subject).ifBlank { "Conversation" }, Modifier.weight(1f),
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!large && last != null) Label(age(System.currentTimeMillis(), last.createdAt), muted, 12)
            }
            if (large && last != null) Label(age(System.currentTimeMillis(), last.createdAt), muted, 12)
            if (last != null) Row(verticalAlignment = Alignment.CenterVertically) {
                if (last.fromHuman) Icon(Icons.Default.Person, "You", Modifier.size(18.dp), lime)
                Label(if (last.fromHuman) "You: ${last.body}" else "Goblin · ${g.agentName}: ${last.body}",
                    if (last.fromHuman) lime else muted, 14)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (owed) Tag("! Your reply", amber, goldTint)
                if (thread.status == "blocking") Tag("Blocking")
                val unread = thread.messages.count { it.unread && !it.fromHuman }
                if (unread > 0) Tag("$unread unread")
                if (thread.status == "resolved") Label("Resolved " + age(System.currentTimeMillis(), thread.changedAt).let {
                    if (it == "now") it else "$it ago"
                }, muted, 12)
            }
        }
    }
}

@Composable
internal fun TrackedRing() = CircularProgressIndicator(Modifier.size(16.dp),
    strokeWidth = 2.dp, trackColor = lime.copy(alpha = .24f),
    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)

@Composable
internal fun ChatActivity(g: Goblin) {
    when (g.phase) {
        SessionPhase.STARTING, SessionPhase.STOPPING -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TrackedRing()
                Label(if (g.phase == SessionPhase.STARTING) "Starting…" else "Stopping…", muted, 13)
            }
            return
        }
        SessionPhase.STOPPED -> return Tag("Stopped")
        SessionPhase.FAILED -> return Tag("Failed")
        SessionPhase.RUNNING -> Unit
    }
    val word = when (g.activity) {
        Activity.WAITING -> "◷ waiting for you"
        Activity.WORKING -> "● working"
        Activity.IDLE -> "○ idle"
        Activity.UNKNOWN -> "? unknown"
        null -> return
    }
    Text(word, color = g.activity.tint, fontSize = 13.sp, lineHeight = 17.sp)
}

@Composable
internal fun ChatContext(g: Goblin, host: String) {
    @Composable fun chip(value: String, icon: Int, kind: String) {
        val tint = when (icon) { R.drawable.server -> blue; R.drawable.members -> lime; else -> muted }
        Row(Modifier.background(tint.copy(alpha = .12f), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .padding(7.dp, 5.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(painterResource(icon), kind, Modifier.size(with(LocalDensity.current) { 13.sp.toDp() }), tint)
            Text(plain(value), color = tint, fontSize = 12.sp, lineHeight = 16.sp,
                fontFamily = if (icon == R.drawable.chat_branch) FontFamily.Monospace else null,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        chip(host, R.drawable.server, "Host")
        g.project?.let { chip(it.projectName, R.drawable.chat_folder, "Project") }
        g.branch?.let { chip(it, R.drawable.chat_branch, "Branch") }
        g.raid?.let { chip(it.name, R.drawable.members, "Raid") }
    }
}
