package io.github.hansffu.goblins.inbox

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.conversation.profile
import io.github.hansffu.goblins.conversation.thread
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.home.NoConnection
import io.github.hansffu.goblins.home.NoHosts
import io.github.hansffu.goblins.home.hostNames
import io.github.hansffu.goblins.home.title
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.notifications.NotificationSettings
import io.github.hansffu.goblins.notifications.Notifications
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*
import kotlinx.coroutines.delay

private enum class Filter { ALL, NEEDS_YOU, CONVERSATIONS, REQUESTS, HISTORY }

internal fun age(now: Long, time: Long): String {
    val minutes = (now - time).coerceAtLeast(0) / 60000
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "$minutes min"
        minutes < 1440 -> "${minutes / 60} h"
        else -> "${minutes / 1440} d"
    }
}

@Composable
internal fun InboxScreen(state: Overview, model: InboxViewModel, links: InboxLinks, notifications: Notifications? = null) {
    val latest by rememberUpdatedState(state)
    var held by remember { mutableStateOf<Overview?>(null) }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.pressed }) {
                        if (held == null) held = latest
                    } else held = null
                }
            }
        } finally { held = null }
    }) {
        Queue(held ?: state, model, links, notifications)
    }
}

@Composable
private fun Queue(state: Overview, model: InboxViewModel, links: InboxLinks, notifications: Notifications?) {
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { delay(30000); now = System.currentTimeMillis() }
    }
    val ui by model.uiState.collectAsStateWithLifecycle()
    val pending by model.unconfirmed.collectAsStateWithLifecycle()
    var previous by remember { mutableStateOf(state) }
    val leaving = remember { mutableStateMapOf<CardKey, Leaving>() }
    LaunchedEffect(state) {
        model.reconcile(previous, state) { key, value -> leaving[key] = value }
        previous = state
    }
    for ((key, value) in leaving) LaunchedEffect(key, value) {
        delay(3000)
        leaving.remove(key)
    }
    val showItem = { item: WaitingItem -> show(state, item, model, links) }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(16.dp))
        Heading("Inbox")
        if (state.connected.isNotEmpty()) QueueFilters(state, filter) { filter = it }
        key(filter) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                notifications?.let { NotificationSettings(it) }
                when {
                    state.hosts.isEmpty() -> NoHosts(links.onAddHost)
                    state.connected.isEmpty() -> NoConnection(state, onHosts = links.onHosts)
                    else -> {
                        if (state.loadingMailbox) Text("Updating Inbox…", color = muted)
                        InboxRows(state, filter, leaving, now, { filter = Filter.HISTORY }, showItem) { item, note ->
                            val key = state.keyOf(item)
                            QueueCard(state.host(item.id), item, now, ui.busy[key], ui.picks[key], ui.errors[key],
                                pending.values.firstOrNull(item::matches), note, showItem,
                                onPick = { model.pick(key, it) },
                                onAnswer = { model.submit(key, item, it) },
                                onDecision = { model.submit(key, item, approve = it) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueFilters(state: Overview, filter: Filter, select: (Filter) -> Unit) {
    val inbox = state.inbox
    fun count(name: String, n: Int) = if (state.loadingMailbox) name else "$name $n"
    val requests = inbox.requests.size
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((type, label) in listOf(
            Filter.ALL to count("All", inbox.allCount),
            Filter.NEEDS_YOU to count("Needs you", inbox.needsYou.size),
            Filter.CONVERSATIONS to count("Conversations", inbox.conversationCount),
            Filter.REQUESTS to if (state.loadingMailbox && requests == 0) "Requests" else "Requests $requests",
            Filter.HISTORY to "History",
        )) {
            val bring = remember { BringIntoViewRequester() }
            val selected = filter == type
            if (selected) LaunchedEffect(Unit) { bring.bringIntoView() }
            FilterChip(selected, { select(type) }, { Label(label, if (selected) lime else muted, 13) },
                modifier = Modifier.bringIntoViewRequester(bring),
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = greenTint))
        }
    }
}

@Composable
private fun Section(title: String, count: Int, order: String) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Label("$title · $count", muted, 12, true, Modifier.semantics { heading() })
        if (count > 1) Label(order, muted, 12)
    }
}

@Composable
private fun InboxRows(
    state: Overview, filter: Filter, leaving: Map<CardKey, Leaving>, now: Long,
    history: () -> Unit, showItem: (WaitingItem) -> Unit,
    card: @Composable (WaitingItem, String?) -> Unit,
) {
    val inbox = state.inbox
    if (filter == Filter.HISTORY) {
        Text("Resolved conversations and decisions from connected Hosts. Some records or times may be missing.",
            color = muted, fontSize = 13.sp)
        if (inbox.history.isEmpty() && !state.loadingMailbox)
            Text("No history on ${state.hostNames()}")
        for (item in inbox.history) key(state.keyOf(item)) {
            HistoryRow(state, item, now, showItem)
        }
        return
    }

    val items = inbox.needsYou.toMutableList()
    val notes = leaving.filter { (key, _) -> state.host(key.item.entry, key.instance) != null &&
        inbox.needsYou.none { state.keyOf(it) == key } }
    for (removed in notes.values.sortedBy { it.index }) {
        items.add(removed.index.coerceAtMost(items.size), removed.item)
    }
    val visible = when (filter) {
        Filter.CONVERSATIONS -> items.filter { it.conversation != null }
        Filter.REQUESTS -> items.filter { it.request != null }
        else -> items
    }
    if (visible.isNotEmpty() && !state.loadingMailbox) when (filter) {
        Filter.CONVERSATIONS -> Section("WAITING FOR AN ANSWER", inbox.waitingForAnswer.size, "longest wait first")
        Filter.REQUESTS -> Section("HOST REQUESTS", inbox.requests.size, "oldest first")
        else -> Section("NEEDS YOU", inbox.needsYou.size, "longest wait first")
    }
    for (item in visible) key(state.keyOf(item)) {
        card(item, notes[state.keyOf(item)]?.note)
    }
    val open = if (filter == Filter.ALL || filter == Filter.CONVERSATIONS)
        inbox.openConversations.filter { state.keyOf(it) !in notes } else emptyList()
    if (open.isNotEmpty()) {
        if (!state.loadingMailbox) Section("OPEN CONVERSATIONS", inbox.openConversations.size, "latest first")
        for (item in open) key(state.keyOf(item)) { card(item, null) }
    }
    if (visible.isEmpty() && open.isEmpty() && !state.loadingMailbox) Text(when (filter) {
        Filter.CONVERSATIONS -> "No open conversations on ${state.hostNames()}"
        Filter.REQUESTS -> "No Host requests waiting on ${state.hostNames()}"
        else -> "Nothing waiting on ${state.hostNames()}"
    })
    if (filter == Filter.REQUESTS && !state.loadingMailbox) {
        Panel { Link(history, actionLabel = "Show History") {
            Label("Decided today · ${inbox.decidedToday(now)}", modifier = Modifier.weight(1f))
        } }
    }
}

private fun show(state: Overview, item: WaitingItem, model: InboxViewModel, links: InboxLinks) {
    val profile = state.profile(item.goblin.id)
    val thread = item.conversation
    if (thread != null) {
        model.markRead(profile.instance, thread)
        links.onThreadPage(profile.thread(thread.id.remote))
    } else links.onReview(Review(profile.entry, profile.instance, profile.goblin, item.id.remote, item.request?.approval, item.request?.approved != null))
}

internal val coral = Color(0xFFFF987B)

@Composable
private fun QueueCard(
    host: HostOverview, item: WaitingItem, now: Long, busy: String?, pick: Pick?, error: String?,
    pending: Send?, note: String?, showItem: (WaitingItem) -> Unit, onPick: (Pick?) -> Unit,
    onAnswer: (String) -> Unit, onDecision: (Boolean) -> Unit,
) {
    val thread = item.conversation
    val waiting = thread?.status == "blocking" && !thread.answered
    val command = item.request?.kind == RequestKind.HOST_COMMAND
    val shape = RoundedCornerShape(18.dp)
    val background = when {
        command -> Color(0xFF251814)
        waiting -> Color(0xFF211D13)
        else -> panel
    }
    val border = when {
        command -> Color(0xFF693629)
        waiting -> Color(0xFF55411B)
        else -> line
    }
    Column(Modifier.fillMaxWidth().clip(shape).background(background).border(1.dp, border, shape)
        .clickable(enabled = note == null, onClickLabel = if (thread == null) "Review" else "Open conversation") {
            showItem(item)
        }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val time = age(now, if (thread != null && !waiting) thread.lastActivity else item.since)
        val enabled = busy == null && pending == null && note == null
        if (thread != null) {
            IdentityLine(host.entry.label, item, time, done = !waiting)
            val message = thread.latest
            Preview(thread, if (waiting) 4 else 2)
            if (waiting && message?.fromHuman == true) {
                Text("${plain(item.goblin.agentName)} is waiting on you", color = muted)
                Label("Open conversation ›", muted, 13, modifier = Modifier.align(Alignment.End))
            } else if (waiting && message != null) {
                if (thread.earlier > 0) Label("+${thread.earlier} earlier question" +
                    if (thread.earlier == 1) "" else "s", muted, 12)
                val mailbox = host.live?.mailbox
                if (enabled && mailbox != MailboxFreshness.LOADING)
                    Answers(item, message, mailbox == MailboxFreshness.CURRENT, pick, error, onPick, onAnswer)
            }
        } else RequestBody(host.entry, item, time, enabled, onDecision, showItem)
        when {
            note != null -> Tag(note)
            busy != null -> Label(busy, muted)
            pending != null -> {
                Tag("◷ Unconfirmed")
                if (pending.body.isNotEmpty()) Text(plain(pending.body), color = amber)
                Text(if (thread == null) "Decision not confirmed. The request still shows as waiting." else "Couldn’t confirm the Server got this. Waiting for evidence from the Server.", color = muted)
            }
            else -> if (thread == null) error?.let { Text(it, color = coral) }
        }
    }
}

@Composable
private fun IdentityLine(host: String, item: WaitingItem, time: String, done: Boolean = false) {
    val large = LocalDensity.current.fontScale >= 1.5f
    val subject = item.conversation?.subject
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.weight(1f).alignByBaseline(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val name = item.goblin.displayName
            // Allow line breaks in hyphenated names without changing their accessible text.
            val display = if (large) name.replace("-", "-\u200b") else name
            Text(display, Modifier.semantics { text = AnnotatedString(name) },
                color = if (done) palette.onSurface else amber, fontSize = 13.sp, lineHeight = 17.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            if (!large && !subject.isNullOrBlank()) {
                Label("›", muted, 13)
                Label(subject, muted, 13, modifier = Modifier.weight(1f))
            }
        }
        if (item.conversation?.unread == true) {
            Box(Modifier.semantics { contentDescription = "Unread" }) { Dot(lime) }
        }
        Label(time, muted, 12, modifier = Modifier.alignByBaseline())
    }
    if (large && !subject.isNullOrBlank()) Label(subject, muted, 13)
    Origin(host, item.goblin)
}

@Composable
private fun Origin(host: String, goblin: Goblin) {
    FlowRow(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = goblin.context(host) },
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(painterResource(R.drawable.server), null, Modifier.size(with(LocalDensity.current) { 13.sp.toDp() }), blue)
            Text(plain(host), color = blue, fontSize = 12.sp, lineHeight = 16.sp)
        }
        goblin.raid?.let { Text("· ${plain(it.name)}", color = muted, fontSize = 12.sp, lineHeight = 16.sp) }
        goblin.project?.let { Label("› ${it.projectName}", muted, 12) }
        goblin.branch?.let { Text("› ${plain(it)}", color = muted, fontSize = 12.sp, lineHeight = 16.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace) }
    }
}

@Composable
private fun ColumnScope.Answers(
    item: WaitingItem, message: Message, current: Boolean, pick: Pick?, error: String?,
    onPick: (Pick?) -> Unit, onAnswer: (String) -> Unit,
) {
    if (pick != null && pick.message != message.id) {
        val edit = remember { FocusRequester() }
        AlertDialog(onDismissRequest = {}, title = { Text("New message") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Label(item.goblin.displayName, muted, 12)
                Text(plain(message.body), Modifier.fillMaxWidth().background(goldTint, RoundedCornerShape(10.dp)).padding(12.dp))
                Spacer(Modifier.height(12.dp))
                Label("Your reply", muted, 12)
                Text(plain(pick.body))
            }
        }, confirmButton = {
            TextButton({ onAnswer(pick.body) }, enabled = current) { Text("Send as written") }
        }, dismissButton = {
            TextButton({ onPick(null) }) { Text("Discard") }
            TextButton({ onPick(Pick(message.id, pick.body, true)) }, Modifier.focusRequester(edit)) {
                Text("Edit")
            }
            LaunchedEffect(edit) { edit.requestFocus() }
        })
        return
    }
    if (pick?.editing == true) {
        OutlinedTextField(pick.body, { onPick(pick.copy(body = it)) }, label = { Text("Your reply") })
        TextButton({ onPick(null) }) { Text("Discard") }
    } else {
        if (message.options.isEmpty() || message.options.any { plain(it) != it || it.isBlank() }) {
            Label("Open conversation ›", muted, 13, modifier = Modifier.align(Alignment.End))
            return
        }
        Text("Goblin’s suggested answers", fontSize = 12.sp, lineHeight = 16.sp, color = muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            message.options.forEach { option ->
                val selected = pick?.body == option
                FilterChip(selected, {
                    if (selected) onPick(null) else onPick(Pick(message.id, option))
                }, { Text(plain(option), color = amber, fontSize = 13.sp) },
                    leadingIcon = if (selected) {{ Icon(Icons.Default.Check, null, tint = amber) }} else null,
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF594019)),
                    border = BorderStroke(1.dp, amber.copy(alpha = if (selected) 1f else .5f)))
            }
        }
    }
    error?.let {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, null, Modifier.size(18.dp), coral)
            Text(it, color = coral)
        }
    }
    Button({ if (pick != null) onAnswer(pick.body) }, Modifier.align(Alignment.End),
        enabled = current && !pick?.body.isNullOrBlank()) { Text("Send") }
}

@Composable
private fun RequestBody(host: ServerEntry, item: WaitingItem, time: String, enabled: Boolean,
    onDecision: (Boolean) -> Unit, showItem: (WaitingItem) -> Unit) {
    val request = checkNotNull(item.request)
    val (symbol, tint) = when (request.kind) {
        RequestKind.PACKAGE -> "◇" to Color(0xFFC6A7FF)
        RequestKind.PORT -> "↗" to blue
        RequestKind.DOCKER -> "▦" to Color(0xFF84DBCD)
        RequestKind.DEV_SHELL -> "{}" to amber
        RequestKind.HOST_COMMAND -> ">_" to coral
        RequestKind.RAID_OWNER -> "♙" to lime
    }
    val detail = plain(request.detail)
    val quick = request.quick && item.goblin.project != null && detail == request.detail
    val inline = request.kind == RequestKind.PACKAGE
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Box(Modifier.background(tint.copy(alpha = .12f), RoundedCornerShape(12.dp)).size(40.dp),
            contentAlignment = Alignment.Center) {
            if (inline) Icon(painterResource(R.drawable.parcel), null, tint = tint)
            else Text(symbol, Modifier.clearAndSetSemantics {}, tint, 19.sp)
        }
        Column(Modifier.weight(1f)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Label(request.kind.title, if (request.kind == RequestKind.HOST_COMMAND) coral else palette.onSurface, bold = true, modifier = Modifier.alignByBaseline())
                if (inline) Text(detail, Modifier.alignByBaseline(), fontFamily = FontFamily.Monospace,
                    fontSize = 15.sp, lineHeight = 19.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(plain(item.goblin.agentName), Modifier.weight(1f, false), color = muted, fontSize = 13.sp,
                    lineHeight = 17.sp)
                Label("· $time", muted, 13)
            }
        }
    }
    request.port?.let { Text("Port ${it.destination} · ${host.label} → Sandbox", color = muted) }
    if (!inline && detail.isNotEmpty()) Text(detail, fontFamily = FontFamily.Monospace, fontSize = 14.sp,
        maxLines = if (quick) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
    Origin(host.label, item.goblin)
    if (enabled) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        if (quick) Decisions(host, item, onDecision)
        else Button({ showItem(item) }, colors = ButtonDefaults.buttonColors(
            containerColor = if (request.kind == RequestKind.HOST_COMMAND) coral else lime)) { Text("Review") }
    }
}

@Composable
private fun Decisions(host: ServerEntry, item: WaitingItem, onDecision: (Boolean) -> Unit) {
    val request = checkNotNull(item.request)
    val target = "${request.kind.title} ${plain(request.detail)} for ${plain(item.goblin.agentName)}"
    key(request, request.context(item.goblin), host.account) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton({ onDecision(false) },
                Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Deny $target" }) {
                Text("✕ Deny")
            }
            Button({ onDecision(true) },
                Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Approve $target" }) {
                Text("✓ Approve")
            }
        }
    }
}

@Composable
private fun Preview(thread: Conversation, lines: Int) {
    val message = thread.latest
    val preview = when {
        message == null -> "Latest message unavailable"
        message.fromHuman -> "You: ${plain(message.body)}"
        else -> plain(message.body)
    }
    Text(preview, color = if (thread.unread) palette.onSurface else muted,
        fontSize = 15.sp, lineHeight = 21.sp, maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun HistoryRow(state: Overview, item: WaitingItem, now: Long, showItem: (WaitingItem) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(panel)
        .clickable { showItem(item) }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        val host = state.host(item.id).entry.label
        IdentityLine(host, item, item.historyTime?.let { age(now, it) } ?: "Time unknown", done = true)
        val request = item.request
        if (request == null) {
            Preview(checkNotNull(item.conversation), 2)
            Label("✓ Resolved", lime, 14)
        } else {
            val ask = when (request.kind) {
                RequestKind.DOCKER -> "Docker access · $host"
                RequestKind.DEV_SHELL -> "Dev shell refresh · ${item.goblin.project?.projectName ?: host}"
                RequestKind.PORT -> "Port ${request.port?.destination ?: "forward"} · $host → Sandbox"
                else -> "${request.kind.title} ${request.detail}"
            }
            Text(plain(ask), fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (request.approved == true) Label("✓ Approved", lime, 14) else Label("✕ Denied", coral, 14)
        }
    }
}
