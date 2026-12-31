@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package io.github.hansffu.goblins.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.notifications.Notifications
import io.github.hansffu.goblins.notifications.RecoveredReplies
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun NewConversation(
    state: Overview, back: () -> Unit, route: NewThread, model: ConversationViewModel,
    show: (ThreadPage) -> Unit,
) {
    val ui by model.uiState.collectAsStateWithLifecycle()
    val profile = Profile(route.entry, route.instance, route.goblin)
    val key = profile.thread("")
    val saved = ui.draft(key)
    val draft = if (saved.body.isEmpty() && saved.subject == null && route.denial != null)
        saved.copy(subject = "Denied: ${route.denial}") else saved
    val sending = key in ui.sending
    val host = state.host(route.entry, route.instance)
    val id = ItemId(route.entry, route.goblin)
    val g = host?.identity(id)
    // The destination owns navigation. A receipt arriving after Back cannot redirect a later visit.
    var created by rememberSaveable { mutableStateOf<String?>(null) }
    var sentBody by remember { mutableStateOf("") }
    var sentTitle by remember { mutableStateOf("") }
    var slow by remember { mutableStateOf(false) }
    val opening = created != null
    val listed = host?.live?.conversations?.find { it.goblin == id && it.id.remote == created }
    LaunchedEffect(created, listed?.id) {
        val conversation = created ?: return@LaunchedEffect
        if (listed != null) show(profile.thread(conversation))
        else {
            kotlinx.coroutines.delay(10_000)
            slow = true
        }
    }
    val pending by model.unconfirmed.collectAsStateWithLifecycle()
    val blocked = !sending && !opening && pending.values.any { it.blocks(id, null, null, draft.body) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(opening) { if (opening) focus.clearFocus() }
    Page(back, "New conversation", footer = {
        if (opening) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { TrackedRing() }
        else if (g?.phase == SessionPhase.RUNNING && ui.ready) Button({
            sentBody = draft.body
            sentTitle = draft.title
            model.submit(draft, null) { created = it }
        }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !sending && !blocked && draft.body.isNotBlank()) {
            Text(if (sending) "Sending…" else if (draft.failed && !blocked) "Retry" else "Send")
        }
    }) {
        if (!sending) Pending(key, model)
        if (g == null && !opening) return@Page Unavailable()
        if (g != null) {
            Label(g.agentName, bold = true, size = 20)
            ChatContext(g, host.entry.label)
        }
        if (!ui.ready) return@Page
        if (opening) {
            Text(if (slow) "Sent. Waiting for the Server to list it." else "Opening conversation…",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = muted)
            if (slow) TextButton(back) { Text(g?.let { "Back to ${plain(it.agentName)}" } ?: "Back") }
        } else if (g != null && g.phase != SessionPhase.RUNNING) return@Page ReadOnlyNotice(g)
        if (blocked) DuplicateNotice()
        val messageFocus = remember { FocusRequester() }
        LaunchedEffect(route) { if (route.denial != null && !opening && !sending) messageFocus.requestFocus() }
        OutlinedTextField(if (opening) sentBody else draft.body, { model.edit(draft.copy(body = it, failed = false)) },
            Modifier.fillMaxWidth().focusRequester(messageFocus), readOnly = opening || sending, minLines = 3, maxLines = 6, label = { Text("Message") })
        OutlinedTextField(if (opening) sentTitle else draft.title, { model.edit(draft.copy(subject = it, failed = false)) },
            Modifier.fillMaxWidth(), readOnly = opening || sending, singleLine = true, label = { Text("Subject") })
        if (draft.failed && !blocked) Text("Not sent", color = palette.error)
        if (draft.failed) TextButton({ model.clear(draft) }) { Text("Delete") }
    }
}

@Composable
private fun ReadOnlyNotice(g: Goblin) {
    val name = plain(g.agentName)
    Text(when (g.phase) {
        SessionPhase.STARTING -> "$name is starting. You can send once it's running."
        SessionPhase.STOPPING -> "$name is stopping. You can still read this conversation."
        else -> "$name isn't running. You can still read this conversation."
    }, Modifier.padding(12.dp), color = muted)
}

@Composable
private fun DuplicateNotice() {
    Text("◷ An earlier message is still unconfirmed. It wasn’t sent again.",
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun ConversationScreen(
    state: Overview, back: () -> Unit, route: ThreadPage, model: ConversationViewModel,
    onProfile: (Profile) -> Unit, notifications: Notifications? = null,
    ui: ConversationState = model.uiState.collectAsStateWithLifecycle().value,
    onTerminal: (TerminalPage) -> Unit = {},
) {
    val profile = Profile(route.entry, route.instance, route.goblin)
    val host = state.host(route.entry, route.instance)
    val g = host?.identity(ItemId(route.entry, route.goblin))
    val thread = host?.live?.conversations?.find { it.id.remote == route.thread && it.goblin == g?.id }
    if (g == null || thread == null) return Page(back, "Conversation") {
        Pending(route, model)
        if (host?.live != null && host.live?.mailbox != MailboxFreshness.CURRENT) Text("Updating conversation…")
        else Unavailable()
    }
    val pending by model.unconfirmed.collectAsStateWithLifecycle()
    val live = host.live
    // An attached Terminal needs the Goblin screen's take-over question.
    val openTerminal = if (live == null || g.id !in host.goblins) null else ({
        if (g.terminalAttached || g.acp) onProfile(profile)
        if (!g.terminalAttached) onTerminal(TerminalPage(route.entry, route.instance, route.goblin, live.connectionId, false, acp = g.acp))
    })
    val content = ThreadContent(host, g, thread, route, ui, pending.values, openTerminal)
    content.ThreadBody(
        back = back, onProfile = { onProfile(profile) }, change = { model.change(profile, it) },
        edit = model::edit, discard = model::clear, send = { draft, direct -> model.submit(draft, thread, direct = direct) },
        check = model::checkDirect, dismissDirect = model::dismissDirect, dismissRefusal = { model.dismissRefusal(route) },
        markRead = { model.markRead(route.instance, thread) }, acknowledge = { model.acknowledge(route) },
    ) { seen ->
        notifications?.let {
            RecoveredReplies(it, route, model, content.draft, content.sending == null && content.running, seen)
        }
    }
}

private class Viewport(
    val list: LazyListState, val seen: String?, val firstUnread: String, val marker: Boolean,
    val reopened: Boolean, val jump: () -> Unit, val scrollTo: (Int) -> Unit,
)

@Composable
private fun ThreadContent.rememberViewport(markRead: () -> Unit, acknowledge: () -> Unit): Viewport {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var marker by rememberSaveable { mutableStateOf(false) }
    var seen by rememberSaveable { mutableStateOf(latest) }
    var previous by rememberSaveable { mutableStateOf(latest) }
    var wasResolved by rememberSaveable { mutableStateOf(resolved) }
    var reopened by rememberSaveable { mutableStateOf(false) }
    val firstUnread = rememberSaveable { thread.messages.firstOrNull { !it.fromHuman && it.unread }?.id?.remote.orEmpty() }
    fun jump() { scope.launch { list.scrollToItem(0); marker = false; seen = latest } }
    LaunchedEffect(list, latest) {
        snapshotFlow { !list.canScrollBackward }.collect { atBottom ->
            if (atBottom) {
                marker = false
                seen = latest
            }
        }
    }
    LaunchedEffect(current, latest) {
        if (current) {
            markRead()
            if (previous != latest) {
                if (!list.canScrollBackward || seen == latest) jump()
                else marker = true
                previous = latest
            }
        }
    }
    LaunchedEffect(resolved) {
        reopened = !resolved && wasResolved
        wasResolved = resolved
    }
    LaunchedEffect(received, latest) {
        if (received != null) {
            jump()
            if (append == null) acknowledge()
        }
    }
    return Viewport(list, seen, firstUnread, marker, reopened, ::jump) { scope.launch { list.scrollToItem(it) } }
}

@Composable
private fun ThreadContent.ThreadBody(
    back: () -> Unit, onProfile: () -> Unit, change: (Conversation) -> Unit,
    edit: (Draft) -> Unit, discard: (Draft) -> Unit, send: (Draft, Boolean) -> Unit,
    check: (Send) -> Unit, dismissDirect: (Send) -> Unit, dismissRefusal: () -> Unit,
    markRead: () -> Unit, acknowledge: () -> Unit, recovered: @Composable (String?) -> Unit,
) {
    val viewport = rememberViewport(markRead, acknowledge)
    val seen = viewport.seen
    val focus = remember { FocusRequester() }
    var confirm by remember { mutableStateOf<Conversation?>(null) }
    var review by remember { mutableStateOf<Draft?>(null) }
    var reviewDirect by remember { mutableStateOf(false) }
    fun submit(value: Draft, direct: Boolean = false) {
        if (value.seen == latest) send(value, direct)
        else {
            review = value
            reviewDirect = direct
        }
    }
    fun reply(message: Message) {
        edit(draft.copy(parent = message.id.remote, seen = draft.seen ?: seen))
        focus.requestFocus()
    }
    confirm?.let { target ->
        Confirm("Resolve anyway?", "${plain(g.agentName)} is waiting for your answer.", "Resolve",
            { confirm = null }) { change(target) }
    }
    review?.let { value ->
        ReplyReview(g, thread, value, enabled, reviewDirect, dismiss = { review = null },
            send = { submit(value.copy(seen = latest), reviewDirect) },
            discard = { discard(value); review = null },
            revise = {
                edit(value.copy(seen = latest, failed = false, suggestion = false))
                review = null
                focus.requestFocus()
            })
    }
    Column(Modifier.fillMaxSize()) {
        ConversationHeader(g, thread, running, resolved, canChange,
            canDiscard = draft.body.isNotEmpty() && sending == null,
            back = back, onProfile = onProfile, change = { change(thread) },
            resolve = {
                if (waiting) confirm = thread else change(thread)
            }, discard = { discard(draft) })
        Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { GoblinIdentity(g) }
        HorizontalDivider()
        MessageHistory(Modifier.weight(1f).fillMaxWidth(), viewport, submit = { submit(it) }, reply = ::reply,
            check = check, dismissDirect = dismissDirect,
            discard = { discard(draft) }, edit = {
                edit(draft.copy(failed = false, suggestion = false))
                focus.requestFocus()
            })
        if (viewport.marker) OutlinedButton(viewport.jump, Modifier.align(Alignment.CenterHorizontally)) { Text("New messages ↓") }
        if (viewport.reopened) Label("Reopened", muted, 13, modifier = Modifier.align(Alignment.CenterHorizontally))
        notice?.takeUnless { it in listOf("Resolved", "Reopened") }?.let {
            Text(it, Modifier.align(Alignment.CenterHorizontally).padding(8.dp), color = muted)
        }
        HorizontalDivider()
        recovered(seen)
        Composer(seen, focus,
            edit = edit, discard = { discard(draft) }, submit = { submit(draft) }, direct = { submit(draft, true) },
            dismissRefusal = dismissRefusal)
    }
}

@Composable
private fun ReplyReview(
    g: Goblin, thread: Conversation, value: Draft, enabled: Boolean, direct: Boolean, dismiss: () -> Unit,
    send: () -> Unit, discard: () -> Unit, revise: () -> Unit,
) {
    val edit = remember { FocusRequester() }
    AlertDialog(onDismissRequest = { dismiss() }, title = { Text("New message") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            thread.messages.takeLastWhile { it.id.remote != value.seen }.forEach {
                Label(if (it.fromHuman) "You" else "Goblin · ${g.agentName}", muted, 12)
                Text(plain(it.body), Modifier.fillMaxWidth().background(if (it.fromHuman) greenTint else goldTint,
                    RoundedCornerShape(10.dp)).padding(12.dp))
            }
            Label(if (direct) "Your direct message" else "Your reply", muted, 12)
            Text(plain(value.body))
        }
    }, confirmButton = {
        TextButton({ dismiss(); send() },
            enabled = enabled && (!value.suggestion || thread.activeQuestion()?.id?.remote == value.parent)) {
            Text(if (direct) "Send direct as written" else "Send as written")
        }
    }, dismissButton = {
        TextButton({ discard() }) { Text("Discard") }
        TextButton({ revise() },
            Modifier.focusRequester(edit)) { Text("Edit") }
        LaunchedEffect(edit) { edit.requestFocus() }
    })
}

@Composable
private fun ConversationHeader(
    g: Goblin, thread: Conversation, running: Boolean, resolved: Boolean, canChange: Boolean,
    canDiscard: Boolean, back: () -> Unit, onProfile: () -> Unit, change: () -> Unit,
    resolve: () -> Unit, discard: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Column(Modifier.weight(1f)) {
            Text(plain(thread.subject).ifBlank { "Conversation" }, Modifier.semantics { heading() },
                maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1,
                overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            if (resolved && running) Label("Resolved", muted, 12) else ChatActivity(g)
        }
        if (running && resolved) TextButton({ change() },
            enabled = canChange) { Text("Reopen") }
        else if (running) TooltipBox(TooltipDefaults.rememberPlainTooltipPositionProvider(),
            { PlainTooltip { Text("Resolve") } }, rememberTooltipState()) {
            IconButton({
                resolve()
            }, enabled = canChange) { Icon(Icons.Default.Check, "Resolve") }
        }
        MoreMenu { close ->
            DropdownMenuItem({ Text("View Goblin") }, { close(); onProfile() })
            if (canDiscard)
                DropdownMenuItem({ Text("Discard draft") }, { close(); discard() })
        }
    }
}

private class ThreadContent(
    host: HostOverview, val g: Goblin, val thread: Conversation,
    route: ThreadPage, ui: ConversationState, pending: Collection<Send>, val openTerminal: (() -> Unit)?,
) {
    private val profile = Profile(route.entry, route.instance, route.goblin)
    val latest = thread.latest?.id?.remote
    val notice = ui.notices[profile]
    val waiting = host.waiting.any { it.conversation == thread }
    val hostLabel = host.entry.label
    val running = g.id in host.goblins
    val current = host.live?.mailbox == MailboxFreshness.CURRENT && thread.completeTail
    val canChange = current && profile !in ui.changing
    val stale = host.live?.mailbox == MailboxFreshness.STALE
    val loading = host.live?.mailbox == MailboxFreshness.LOADING
    val resolved = thread.status == "resolved"
    val draft = ui.draft(route)
    val ready = ui.ready
    val sending = ui.sending[route]
    val sendingDirect = route in ui.direct
    val refused = ui.refused[route]
    val checking = ui.checking
    val available = ready && running && sending == null && route !in ui.accepted
    val enabled = available && current
    val received = ui.accepted[route]
    val append = received?.message?.takeUnless { sent -> thread.messages.any { it.id == sent.id } }
    val history = (thread.messages + listOfNotNull(append)).asReversed()
    val unknown = pending.filter { it.matches(route) && sending == null }
    val blocked = sending == null && draft.body.isNotBlank() &&
        pending.any { it.blocks(g.id, route.thread, draft.parent, draft.body) }
}

@Composable
private fun ThreadContent.MessageHistory(
    modifier: Modifier, viewport: Viewport,
    submit: (Draft) -> Unit, reply: (Message) -> Unit, discard: () -> Unit, edit: () -> Unit,
    check: (Send) -> Unit, dismissDirect: (Send) -> Unit,
) {
    val extra = unknown.size + if (sending != null || draft.failed) 1 else 0
    LazyColumn(modifier, state = viewport.list, reverseLayout = true,
        contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Top)) {
        if (sending != null) item {
            Human(sending.body, if (sendingDirect) "Delivering directly…" else "Sending…", direct = sendingDirect)
        }
        else if (draft.failed) item {
            Column(Modifier.fillMaxWidth().testTag("failed-message"), horizontalAlignment = Alignment.End) {
                Human(draft.body, "Not sent", actions = buildList {
                    if (running && enabled && !blocked) add(CustomAccessibilityAction("Retry") { submit(draft); true })
                    if (running) add(CustomAccessibilityAction("Edit") { edit(); true })
                    add(CustomAccessibilityAction("Delete") { discard(); true })
                })
                FlowRow(horizontalArrangement = Arrangement.End) {
                    if (running) {
                        if (!blocked) TextButton({ submit(draft) }, enabled = enabled) { Text("Retry") }
                        TextButton({ edit() }) {
                            Text("Edit")
                        }
                    }
                    TextButton({ discard() }) { Text("Delete") }
                }
            }
        }
        items(unknown) {
            if (it.direct) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Human(it.body, "Not confirmed", direct = true)
                DirectUnconfirmed(g.agentName, it.operation in checking, openTerminal, { check(it) }, { dismissDirect(it) }, g.acp)
            } else Human(it.body, "Unconfirmed · waiting for the Server")
        }
        items(history, key = { it.id.remote }) { message ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (message.id.remote == viewport.firstUnread) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(Modifier.weight(1f))
                    Label("New", muted, 12)
                    HorizontalDivider(Modifier.weight(1f))
                }
                val parent = history.indexOfFirst { it.id.remote == message.parent }
                if (parent >= 0) Box(Modifier.align(Alignment.End).padding(start = 32.dp)
                    .clickable { viewport.scrollTo(parent + extra) }
                    .heightIn(min = 48.dp), contentAlignment = Alignment.BottomEnd) {
                    Label("↩ ${history[parent].body}", muted, 13)
                }
                if (message.fromHuman) {
                    Human(message.body, if (message.direct) "Taken" else if (message.read) "Read" else "Sent",
                        message.createdAt, history.getOrNull(parent)?.body, direct = message.direct)
                    if (message.direct && message == history.firstOrNull() && running) openTerminal?.let { DirectHint(g, it) }
                }
                else if (message.question) Question(g, thread, message, running,
                    available && draft.body.isEmpty() && unknown.none { it.parent == message.id.remote },
                    current, stale,
                    words = { reply(message) }) { answer ->
                    submit(draft.copy(body = answer, parent = message.id.remote, seen = viewport.seen, suggestion = true))
                } else Panel {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Label("Goblin · ${g.agentName}", muted, 13)
                        MessageBody(message.body)
                        if (running) TextButton({ reply(message) }, enabled = enabled && !draft.failed) { Text("Reply") }
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ChatContext(g, hostLabel)
                Text("Earlier messages may not be shown", color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ThreadContent.Composer(
    seen: String?, focus: FocusRequester, edit: (Draft) -> Unit,
    discard: () -> Unit, submit: () -> Unit, direct: () -> Unit, dismissRefusal: () -> Unit,
) {
    if (!running) ReadOnlyNotice(g)
    else {
        refused?.takeIf { sending == null }?.let {
            Box(Modifier.padding(horizontal = 8.dp)) { DirectRefused(it, openTerminal, dismissRefusal, g.acp) }
            Text("Your text is kept. Tap Send for the inbox, or hold Send › Direct to try again.",
                Modifier.padding(horizontal = 12.dp), muted, 13.sp, lineHeight = 17.sp)
        }
        if (blocked) DuplicateNotice()
        if (resolved) Label("Sending reopens this conversation", muted, 13, modifier = Modifier.padding(horizontal = 12.dp))
        if (!thread.completeTail || loading)
            Label("Updating conversation…", muted, 13)
        if (sending == null && draft.answeredSinceEdit(thread)) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Already answered · Draft kept", Modifier.weight(1f).semantics {
                    liveRegion = LiveRegionMode.Polite
                }, color = muted, style = MaterialTheme.typography.bodySmall)
                TextButton({ discard() }) { Text("Discard") }
            }
        }
        if (draft.parent != null && !draft.failed) Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Replying to “${history.find { it.id.remote == draft.parent }?.body ?: "earlier message"}”",
                muted, 13, modifier = Modifier.weight(1f).padding(start = 12.dp))
            IconButton({ edit(draft.copy(parent = null)) }, enabled = sending == null) {
                Icon(Icons.Default.Close, "Remove reply link")
            }
        }
        MessageComposer(g.agentName, if (draft.failed || sending != null) "" else draft.body, {
            edit(draft.copy(body = it, seen = if (it.isEmpty() && draft.parent == null) null else draft.seen ?: seen))
        }, enabled && !blocked && !draft.failed, submit, direct,
            editable = ready && sending == null && !draft.failed, field = Modifier.focusRequester(focus))
    }
}

@Composable
internal fun MessageComposer(
    name: String, text: String, edit: (String) -> Unit, canSend: Boolean, submit: () -> Unit,
    direct: (() -> Unit)? = null, editable: Boolean = true, field: Modifier = Modifier,
) {
    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, edit, Modifier.weight(1f).then(field), enabled = editable,
            placeholder = { Label("Message $name", muted) },
            maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 5)
        SendButton(canSend && text.isNotBlank(), submit, direct)
    }
}

// A direct message from the Goblin screen opens no conversation, so it belongs to no page here.
private fun Send.matches(route: ThreadPage) = !raidOperation && decision == null && !(direct && target == null) &&
    goblin == ItemId(route.entry, route.goblin) &&
    target.orEmpty() == route.thread && (instance == null || instance == route.instance)

@Composable
private fun Pending(route: ThreadPage, model: ConversationViewModel) {
    val pending by model.unconfirmed.collectAsStateWithLifecycle()
    pending.values.filter { it.matches(route) }.forEach { Human(it.body, "Unconfirmed · waiting for the Server") }
}

@Composable
private fun Human(body: String, status: String, time: Long? = null, quote: String? = null,
                  actions: List<CustomAccessibilityAction> = emptyList(), direct: Boolean = false) {
    val stamp = time?.let { java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)) }
    val announcement = listOfNotNull("You", "Direct".takeIf { direct }, stamp, quote?.let { "Replying to ${plain(it)}" },
        body, status).joinToString(", ")
    Column(Modifier.fillMaxWidth().padding(start = 32.dp).semantics(mergeDescendants = true) {
        contentDescription = announcement
        customActions = actions
    },
        horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val shape = RoundedCornerShape(16.dp)
        Column(Modifier.background(if (direct) violetTint else greenTint, shape)
            .then(if (direct) Modifier.border(1.dp, violet.copy(alpha = .35f), shape) else Modifier).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (direct) DirectTag()
            Text(body)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val color = when {
                status == "Not sent" -> palette.error
                status == "Not confirmed" -> amber
                direct -> violet
                else -> muted
            }
            if (status.endsWith("…")) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp,
                color = if (direct) violet else lime, trackColor = (if (direct) violet else lime).copy(alpha = .24f),
                strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)
            else if (status.startsWith("Unconfirmed") || status == "Not confirmed") Text("◷", color = color)
            else Icon(when {
                status == "Not sent" -> Icons.Default.Warning
                else -> Icons.Default.Check
            }, null, Modifier.size(16.dp), color)
            if (status == "Read") Icon(Icons.Default.Check, null, Modifier.size(16.dp), color)
            Text((stamp?.let { "$it · " } ?: "") + status, color = color, fontSize = 13.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun Question(g: Goblin, thread: Conversation, message: Message, running: Boolean, available: Boolean,
                     current: Boolean, refreshing: Boolean, words: () -> Unit, send: (String) -> Unit) {
    val enabled = available && current
    val answer = thread.answerTo(message)
    val active = running && thread.activeQuestion() == message
    var choice by rememberSaveable(message.id.remote, active) { mutableStateOf<String?>(null) }
    val tint = if (active) amber else muted
    val options = message.options.filter { it.isNotBlank() && plain(it) == it }.distinct()
    val blocking = active && thread.status == "blocking"
    Column(Modifier.fillMaxWidth().background(if (active) goldTint else panel, RoundedCornerShape(18.dp))
        .border(1.dp, tint.copy(alpha = .4f), RoundedCornerShape(18.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (blocking) "?  QUESTION · BLOCKING" else "?  QUESTION", color = tint,
                style = MaterialTheme.typography.labelMedium)
            if (message.context.isNotBlank()) Label("· ${message.context}", muted, 12)
        }
        Text(plain(message.body), fontWeight = FontWeight.SemiBold)
        if (answer != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Check, null, tint = lime)
                Text("You answered: ${plain(answer.body)}", color = lime)
            }
        } else if (!running) {
            Text(when (g.phase) {
                SessionPhase.STARTING -> "Answer once ${plain(g.agentName)} is running"
                SessionPhase.STOPPING -> "${plain(g.agentName)} is stopping"
                else -> "${plain(g.agentName)} isn't running"
            }, color = muted)
        } else if (!active) {
            Text(if (thread.messages.dropWhile { it != message }.drop(1).any { it.question })
                "Replaced by a newer question" else "Earlier question", color = muted)
        } else {
            val recommendation = message.recommendation
            if (!recommendation.isNullOrBlank() && recommendation !in options)
                Text("${plain(g.agentName)} suggests: ${plain(recommendation)}", color = muted)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                options.forEach { option ->
                    val selected = choice == option
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .border(1.dp, if (selected) amber else amber.copy(alpha = .3f), RoundedCornerShape(12.dp))
                        .selectable(selected, enabled, Role.RadioButton) { choice = option }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RadioButton(selected, null, enabled = enabled, colors = RadioButtonDefaults.colors(selectedColor = amber))
                        Column {
                            Text(option)
                            if (option == recommendation) Text("✧ ${plain(g.agentName)} suggests", color = muted,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            val wide = if (LocalDensity.current.fontScale > 1.15f) Modifier.fillMaxWidth() else Modifier
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(words, wide.heightIn(min = 48.dp), enabled = enabled,
                    contentPadding = PaddingValues(12.dp)) { Text("Answer in words", color = palette.onSurface) }
                if (options.isNotEmpty()) Button({ choice?.let(send) }, wide.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(12.dp), enabled = enabled && choice != null,
                    colors = if (available && refreshing && choice != null) ButtonDefaults.buttonColors(
                        containerColor = amber, disabledContainerColor = amber.copy(alpha = .65f),
                        disabledContentColor = palette.background)
                    else ButtonDefaults.buttonColors(containerColor = amber, disabledContentColor = muted)) {
                    Text("Send answer")
                }
            }
        }
    }
}
