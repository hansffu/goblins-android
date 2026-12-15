package io.github.hansffu.goblins

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.domain.*
import kotlinx.coroutines.delay

private enum class Filter { QUESTIONS, REQUESTS, DONE }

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
internal fun ShellUi.InboxScreen(model: InboxModel, notifications: Notifications? = null) {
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
        ShellUi(held ?: state, open, back).Queue(model, notifications)
    }
}

private data class Leaving(val item: WaitingItem, val note: String, val index: Int)

@Composable
private fun ShellUi.Queue(model: InboxModel, notifications: Notifications?) {
    var filter by rememberSaveable { mutableStateOf<Filter?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { delay(30000); now = System.currentTimeMillis() }
    }
    val pending by model.manager.unconfirmed.collectAsState()
    var previous by remember { mutableStateOf(state) }
    val leaving = remember { mutableStateMapOf<CardKey, Leaving>() }
    LaunchedEffect(state) {
        val current = state.waiting.associateBy { state.keyOf(it) }
        previous.waiting.forEachIndexed { index, item ->
            val key = previous.keyOf(item)
            val host = state.host(key.item.entry, key.instance) ?: return@forEachIndexed
            if (key in current) return@forEachIndexed
            if (item.conversation != null && (host.live?.mailbox != MailboxFreshness.CURRENT ||
                    previous.host(item.id).live?.mailbox != MailboxFreshness.CURRENT)) return@forEachIndexed
            val thread = host.conversations.find { it.id == item.id }
            val request = host.live?.requests?.find { it.id == item.id && it.approval == key.approval }
            if (model.handledHere(key, item, thread, request)) return@forEachIndexed
            val note = when {
                key.goblin !in host.goblins -> "Goblin stopped"
                item.conversation != null && thread?.answered == true -> "Already answered"
                item.conversation != null && thread == null -> "Conversation unavailable"
                item.conversation != null -> "No longer blocking"
                request?.approved != null -> if (request.approved == true) "Already decided · Approved" else "Already decided · Denied"
                request == null && host.live?.requests?.any { it.id == item.id } == true -> "Request changed"
                request?.state == "withdrawn" -> "Withdrawn"
                request?.state == "expired" -> "Expired"
                else -> "Request unavailable"
            }
            leaving[key] = Leaving(item, note, index)
            if (model.picks[key]?.editing != true) model.picks.remove(key)
            model.errors.remove(key)
        }
        model.retainWaiting(current)
        previous = state
    }
    for ((key, value) in leaving) LaunchedEffect(key, value) {
        delay(3000)
        leaving.remove(key)
    }
    val chips = rememberScrollState()
    key(filter) {
        Page {
            Heading("Inbox")
            notifications?.let { NotificationSettings(it) }
            if (state.hosts.isEmpty()) return@Page NoHosts()
            if (state.connected.isEmpty()) return@Page NoConnection()
            val questions = state.waiting.count { it.conversation != null }
            Row(Modifier.drawWithContent {
                drawContent()
                if (chips.canScrollForward) drawRect(Brush.horizontalGradient(
                    listOf(Color.Transparent, palette.background), size.width - 28.dp.toPx(), size.width))
            }.horizontalScroll(chips), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((type, label) in listOf(Filter.QUESTIONS to "Questions $questions",
                    Filter.REQUESTS to "Host requests ${state.waiting.size - questions}", Filter.DONE to "Done")) {
                    FilterChip(filter == type, { filter = type.takeUnless { filter == it } },
                        { Label(label, if (filter == type) lime else muted, 13) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = greenTint))
                }
            }
            if (state.loadingMailbox) Text("Updating Inbox…", color = muted)
            if (filter == Filter.DONE) {
                Text("Retained answers and decisions from connected Hosts. Some records or times may be missing.",
                    color = muted, fontSize = 13.sp)
                if (state.done.isEmpty() && !state.loadingMailbox) Text("No retained answers or decisions")
                for (done in state.done) DoneRow(done, now, model)
                return@Page
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val total = state.waiting.size
                val title = when {
                    filter == null -> "BLOCKING ON YOU · $total"
                    total == 1 -> "1 needs you overall"
                    else -> "$total need you overall"
                }
                Label(title, muted, 12, true, Modifier.semantics { heading() })
                val count = when (filter) {
                    Filter.QUESTIONS -> questions
                    Filter.REQUESTS -> total - questions
                    else -> total
                }
                if (count > 1) Label("longest wait first", muted, 12)
            }
            val items = state.waiting.toMutableList()
            val notes = leaving.filter { (key, _) -> state.host(key.item.entry, key.instance) != null &&
                state.waiting.none { state.keyOf(it) == key } }
            for ((_, removed) in notes.entries.sortedBy { it.value.index }) {
                items.add(removed.index.coerceAtMost(items.size), removed.item)
            }
            val visible = items.filter { when (filter) {
                Filter.QUESTIONS -> it.conversation != null
                Filter.REQUESTS -> it.request != null
                else -> true
            } }
            if (visible.isEmpty() && !state.loadingMailbox) Text(when (filter) {
                Filter.QUESTIONS -> "No questions waiting on ${state.hostNames()}"
                Filter.REQUESTS -> "No Host requests waiting on ${state.hostNames()}"
                else -> "Nothing waiting on ${state.hostNames()}"
            })
            for (item in visible) key(state.keyOf(item)) {
                QueueCard(item, now, model, pending.values.firstOrNull(item::matches), notes[state.keyOf(item)]?.note)
            }
            val answered = state.answered.filter { state.keyOf(it) !in notes }
            if (filter != Filter.REQUESTS && answered.isNotEmpty()) {
                Label("ANSWERED", muted, 12, true, Modifier.semantics { heading() })
                answered.forEach { QueueCard(it, now, model, pending.values.firstOrNull(it::matches), null) }
            }
        }
    }
}

private fun ShellUi.show(item: WaitingItem, model: InboxModel) {
    val profile = state.profile(item.goblin.id)
    val thread = item.conversation
    if (thread != null) {
        model.manager.markRead(profile.instance, thread)
        open(profile.thread(thread.id.remote))
    } else open(Review(profile.entry, profile.instance, profile.goblin, item.id.remote, item.request?.approval, item.request?.approved != null))
}

internal val coral = Color(0xFFFF987B)

@Composable
private fun ShellUi.QueueCard(item: WaitingItem, now: Long, model: InboxModel, pending: Send?, note: String?) {
    val thread = item.conversation
    val answered = thread?.answered == true
    val command = item.request?.kind == RequestKind.HOST_COMMAND
    val key = state.keyOf(item)
    val busy = model.busy[key]
    val shape = RoundedCornerShape(18.dp)
    val background = when {
        command -> Color(0xFF251814)
        thread != null && !answered -> Color(0xFF211D13)
        else -> panel
    }
    val border = when {
        command -> Color(0xFF693629)
        thread != null && !answered -> Color(0xFF55411B)
        else -> line
    }
    Column(Modifier.fillMaxWidth().clip(shape).background(background).border(1.dp, border, shape)
        .clickable(enabled = note == null, onClickLabel = if (thread == null) "Review" else "Open conversation") {
            show(item, model)
        }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val time = age(now, if (answered) checkNotNull(thread?.latest).createdAt else item.since)
        val enabled = busy == null && pending == null && note == null
        if (thread != null) {
            IdentityLine(item, time)
            val message = thread.latest
            if (answered) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.Check, null, tint = lime, modifier = Modifier.size(20.dp))
                    Text("Sent · waiting for ${plain(item.goblin.agentName)} to pick it up", color = muted)
                }
            } else if (message == null) Text("Latest message unavailable", color = muted)
            else if (message.fromHuman) {
                Text("${plain(item.goblin.agentName)} is waiting on you", color = muted)
                Label("Open conversation ›", muted, 13, modifier = Modifier.align(Alignment.End))
            } else {
                Text(plain(message.body), fontSize = 15.sp, lineHeight = 21.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                if (thread.earlier > 0) Label("+${thread.earlier} earlier question" +
                    if (thread.earlier == 1) "" else "s", muted, 12)
                val mailbox = state.host(item.id).live?.mailbox
                if (enabled && mailbox != MailboxFreshness.LOADING)
                    Answers(model, key, item, message, mailbox == MailboxFreshness.CURRENT)
            }
        } else RequestBody(item, time, enabled, model)
        when {
            note != null -> Tag(note)
            busy != null -> Label(busy, muted)
            pending != null -> {
                Tag("◷ Unconfirmed")
                if (pending.body.isNotEmpty()) Text(plain(pending.body), color = amber)
                Text(if (thread == null) "Decision not confirmed. The request still shows as waiting." else "Couldn’t confirm the Server got this. Waiting for evidence from the Server.", color = muted)
            }
            else -> if (thread == null) model.errors[key]?.let { Text(it, color = coral) }
        }
    }
}

@Composable
private fun ShellUi.IdentityLine(item: WaitingItem, time: String, done: Boolean = false) {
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
        if (item.conversation?.unread == false && item.conversation?.answered == false) {
            Label("Read", muted, 12, modifier = Modifier.alignByBaseline())
            Label("·", muted, 12, modifier = Modifier.alignByBaseline())
        }
        Label(time, muted, 12, modifier = Modifier.alignByBaseline())
    }
    if (large && !subject.isNullOrBlank()) Label(subject, muted, 13)
    Origin(item.goblin)
}

@Composable
private fun ShellUi.Origin(goblin: Goblin) {
    val host = state.host(goblin.id).entry.label
    FlowRow(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = goblin.context(host) },
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(painterResource(R.drawable.server), null, Modifier.size(with(LocalDensity.current) { 13.sp.toDp() }), blue)
            Text(plain(host), color = blue, fontSize = 12.sp, lineHeight = 16.sp)
        }
        goblin.project?.let { Text("› ${plain(it.projectName)}", color = muted, fontSize = 12.sp, lineHeight = 16.sp) }
        goblin.branch?.let { Text("› ${plain(it)}", color = muted, fontSize = 12.sp, lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace) }
        goblin.raid?.let { Text("· ${plain(it.name)}", color = muted, fontSize = 12.sp, lineHeight = 16.sp) }
    }
}

@Composable
private fun ColumnScope.Answers(model: InboxModel, key: CardKey, item: WaitingItem, message: Message, current: Boolean) {
    val pick = model.picks[key]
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
            TextButton({ model.submit(key, item, pick.body) }, enabled = current) { Text("Send as written") }
        }, dismissButton = {
            TextButton({ model.picks.remove(key) }) { Text("Discard") }
            TextButton({ model.picks[key] = Pick(message.id, pick.body, true) }, Modifier.focusRequester(edit)) {
                Text("Edit")
            }
            LaunchedEffect(edit) { edit.requestFocus() }
        })
        return
    }
    if (pick?.editing == true) {
        OutlinedTextField(pick.body, { model.picks[key] = pick.copy(body = it) }, label = { Text("Your reply") })
        TextButton({ model.picks.remove(key) }) { Text("Discard") }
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
                    if (selected) model.picks.remove(key) else model.picks[key] = Pick(message.id, option)
                }, { Text(plain(option), color = amber, fontSize = 13.sp) },
                    leadingIcon = if (selected) {{ Icon(Icons.Default.Check, null, tint = amber) }} else null,
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF594019)),
                    border = BorderStroke(1.dp, amber.copy(alpha = if (selected) 1f else .5f)))
            }
        }
    }
    model.errors[key]?.let {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, null, Modifier.size(18.dp), coral)
            Text(it, color = coral)
        }
    }
    Button({ if (pick != null) model.submit(key, item, pick.body) }, Modifier.align(Alignment.End),
        enabled = current && !pick?.body.isNullOrBlank()) { Text("Send") }
}

@Composable
private fun ShellUi.RequestBody(item: WaitingItem, time: String, enabled: Boolean, model: InboxModel) {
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
    request.port?.let { Text("Port ${it.destination} · ${state.host(item.id).entry.label} → Sandbox", color = muted) }
    if (!inline && detail.isNotEmpty()) Text(detail, fontFamily = FontFamily.Monospace, fontSize = 14.sp,
        maxLines = if (quick) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
    Origin(item.goblin)
    if (enabled) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        if (quick) Decisions(item, model)
        else Button({ show(item, model) }, colors = ButtonDefaults.buttonColors(
            containerColor = if (request.kind == RequestKind.HOST_COMMAND) coral else lime)) { Text("Review") }
    }
}

@Composable
private fun ShellUi.Decisions(item: WaitingItem, model: InboxModel) {
    val request = checkNotNull(item.request)
    val target = "${request.kind.title} ${plain(request.detail)} for ${plain(item.goblin.agentName)}"
    key(request, request.context(item.goblin), state.host(item.id).entry.account) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton({ model.submit(state.keyOf(item), item, approve = false) },
                Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Deny $target" }) {
                Text("✕ Deny")
            }
            Button({ model.submit(state.keyOf(item), item, approve = true) },
                Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Approve $target" }) {
                Text("✓ Approve")
            }
        }
    }
}

@Composable
private fun ShellUi.DoneRow(done: Done, now: Long, model: InboxModel) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(panel)
        .clickable { show(done.item, model) }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        IdentityLine(done.item, done.time?.let { age(now, it) } ?: "Time unknown", done = true)
        val host = state.host(done.item.id).entry.label
        val request = done.item.request
        val ask = when (request?.kind) {
            RequestKind.DOCKER -> "Docker access · $host"
            RequestKind.DEV_SHELL -> "Dev shell refresh · ${done.item.goblin.project?.projectName ?: host}"
            RequestKind.PORT -> "Port ${request.port?.destination ?: "forward"} · $host → Sandbox"
            null -> "Asked: ${done.asked}"
            else -> "${request.kind.title} ${done.asked}"
        }
        Text(plain(ask), fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (done.item.request != null) Label(if (done.item.request?.approved == true) "✓ Approved" else "✕ Denied",
            if (done.item.request?.approved == true) lime else coral, 14)
        else Label("You answered: ${done.answer}", lime, 14)
    }
}
