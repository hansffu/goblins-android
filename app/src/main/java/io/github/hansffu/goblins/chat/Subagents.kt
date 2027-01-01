package io.github.hansffu.goblins.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.TerminalStatus
import io.github.hansffu.goblins.ui.components.Chevron
import io.github.hansffu.goblins.ui.components.Label
import io.github.hansffu.goblins.ui.components.plain
import io.github.hansffu.goblins.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

private val activeStates = setOf("running", "working", "requires_action", "in_progress", "pending")

/** A reference to a block in a subagent's conversation, in display order. */
@Serializable
internal data class Part(
    val id: String, val role: String, val start: Int? = null, val end: Int? = null,
    val senderSessionId: String? = null, val recipientSessionId: String? = null,
) {
    val thinking get() = role == "thought" || role == "plan"
    val work get() = thinking || role == "tool"
}

@Serializable
internal data class Subagent(
    val sessionId: String, val parentSessionId: String? = null, val id: String? = null,
    val title: String? = null, val status: String? = null, val cwd: String? = null,
    val description: String? = null, val stopReason: String? = null, val started: Long? = null,
    val elapsed: Long? = null, val cancel: Boolean? = null, val stopping: Boolean? = null,
    val parts: List<Part> = emptyList(),
) {
    val name get() = title?.takeIf { it.isNotBlank() } ?: sessionId
    val running get() = status in activeStates
    val stoppable get() = running && cancel == true && stopping != true
    val workKey get() = "child:$sessionId:"
    val outcome get() = when {
        running -> if (stopping == true) "stopping…" else "running"
        else -> when (stopReason ?: status) {
            "cancelled", "stopped" -> "stopped"
            "error", "failed" -> "failed"
            "idle", "end_turn", "completed", "done" -> "done"
            else -> "ended"
        }
    }

    // The server prefixes tool titles with the name for the parent's transcript.
    fun ownTitle(value: String) = value.removePrefix("$name: ")
}

/** Zero-based Unicode code points, with an exclusive end. */
internal data class TextRange(val start: Int?, val end: Int?)

internal fun String.slice(range: TextRange): String {
    val count = codePointCount(0, length)
    val from = (range.start ?: 0).coerceIn(0, count)
    val to = (range.end ?: count).coerceIn(from, count)
    return substring(offsetByCodePoints(0, from), offsetByCodePoints(0, to))
}

internal fun Block.slice(range: TextRange) = copy(text = text.slice(range))

/** Text from one speaker, or a run of tool calls. */
internal data class ChildItem(val key: String, val heading: String? = null, val text: String? = null,
                              val missing: Boolean = false, val work: TranscriptRow? = null)

internal fun ChatView.conversation(child: Subagent): List<ChildItem> {
    val names = agent?.subagents.orEmpty().associate { it.sessionId to it.name }
    fun name(id: String?) = names[id] ?: "Parent"
    fun body(id: String) = loaded[id]?.let(::display) ?: details[id]
    val result = mutableListOf<ChildItem>()
    var answer: String? = null
    var heading: String? = null
    var i = 0
    while (i < child.parts.size) {
        val first = i
        val part = child.parts[i]
        if (part.work) {
            while (i < child.parts.size && child.parts[i].work) i++
            val run = child.parts.subList(first, i)
            // A thought can resume after a tool, so one block can appear more than once.
            val calls = run.map {
                val block = body(it.id) ?: Block(it.id, it.role, 0, "", true)
                block.copy(kind = it.role, title = if (it.role == "tool") block.title?.let(child::ownTitle) else null)
            }
            val live = child.running && i == child.parts.size
            val key = "${child.workKey}$first"
            result.add(ChildItem(key, work = TranscriptRow(key, Turn(child.sessionId, "subagent", live, calls),
                work = calls, ranges = run.map { TextRange(it.start, it.end) })))
            continue
        }
        i++
        val block = body(part.id)
        val sliced = block?.text?.slice(TextRange(part.start, part.end))
        // The preview or last fetch can end before this part starts.
        val incomplete = block != null && (block.truncated || part.id in loading) &&
            (part.end ?: Int.MAX_VALUE) > block.text.codePointCount(0, block.text.length)
        val text = sliced?.takeUnless { it.isBlank() && incomplete }
        // The final report can repeat the answer that was already streamed.
        val repeats = part.role == "message" && part.senderSessionId == child.sessionId &&
            part.recipientSessionId == child.parentSessionId && !text.isNullOrBlank() &&
            answer?.trim()?.let { it == text.trim() || it.endsWith("\n" + text.trim()) } == true
        answer = if (part.role == "answer") text else null
        if (repeats || part.role == "answer" && text?.isBlank() == true) continue
        val route = when (part.role) {
            "answer" -> "${child.name} → ${name(child.parentSessionId)}"
            "prompt" -> "${name(child.parentSessionId)} → ${child.name}"
            "message" -> if (part.senderSessionId == null || part.recipientSessionId == null) "Message"
                else "${name(part.senderSessionId)} → ${name(part.recipientSessionId)}"
            else -> part.role.replaceFirstChar(Char::uppercase)
        }
        result.add(ChildItem("${child.sessionId}:$first", route.takeIf { it != heading }, text, part.id in missing))
        heading = route
    }
    return result
}

internal fun clock(seconds: Long): String {
    val rest = "%02d".format(seconds % 60)
    return if (seconds < 3600) "${seconds / 60}:$rest" else "${seconds / 3600}:${"%02d".format(seconds / 60 % 60)}:$rest"
}

@Composable
private fun Subagent.time(): String? {
    val ticking = running && elapsed == null && started != null
    val now by produceState(System.currentTimeMillis() / 1000, ticking) {
        while (ticking) {
            value = System.currentTimeMillis() / 1000
            delay(1000)
        }
    }
    return (elapsed ?: if (ticking) now - started!! else null)?.let { clock(it.coerceAtLeast(0)) }
}

/** What a subagent needs from the human, if anything. */
private fun ChatView.need(child: Subagent): String? {
    if (!child.running || child.stopping == true) return null
    val waiting = agent?.pending.orEmpty().filter { requester(it)?.sessionId == child.sessionId }
    return when {
        waiting.isEmpty() -> null
        waiting.any { it.form == null } -> "needs approval"
        else -> "needs an answer"
    }
}

@Composable
private fun Progress(child: Subagent, view: ChatView) {
    val time = child.time()
    val need = view.need(child)
    when {
        need != null -> Label(need, amber, 13)
        child.running -> Label(if (child.stopping == true) "stopping…" else time ?: "running", muted, 13)
        else -> Label(listOfNotNull(if (child.outcome == "done") "✓" else child.outcome, time).joinToString(" "),
            if (child.outcome == "failed") palette.error else muted, 13)
    }
}

@Composable
internal fun SubagentRow(child: Subagent, session: ChatSession, expand: (Inspection) -> Unit, pause: () -> Unit) {
    val view = session.screen
    val open = child.sessionId in view.openChildren
    Row(Modifier.fillMaxWidth().clickable(enabled = view.online) {
        pause()
        session.viewer?.toggleChild(child.sessionId)
    }.padding(start = 12.dp, top = 8.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Label((if (open) "▾ " else "▸ ") + "Subagent", violet, 14)
        Label(child.name, size = 14, modifier = Modifier.weight(1f))
        Progress(child, view)
    }
    if (open) Column(Modifier.fillMaxWidth().padding(start = 16.dp, bottom = 8.dp).drawBehind {
        drawLine(line, Offset.Zero, Offset(0f, size.height), 2.dp.toPx())
    }.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        About(child)
        val items = rememberConversation(view, child)
        if (items.isEmpty()) Label("No messages", muted)
        for (item in items) key(item.key) { ChildContent(item, session, expand, pause) }
        TextButton({ session.open(child.sessionId) }) { Text("Open full screen") }
    }
}

@Composable
private fun rememberConversation(view: ChatView, child: Subagent) =
    remember(child, view.agent?.subagents, view.turns, view.groups, view.details, view.loading, view.missing) { view.conversation(child) }

@Composable
private fun About(child: Subagent) {
    child.cwd?.takeIf { it.isNotBlank() }?.let {
        Text(plain(it), color = muted, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
    child.description?.takeIf { it.isNotBlank() }?.let { Text(readable(it), color = muted) }
}

@Composable
private fun ChildContent(item: ChildItem, session: ChatSession, expand: (Inspection) -> Unit, pause: () -> Unit) {
    if (item.work != null) return ToolWork(item.work, session, expand, pause)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item.heading?.let { Label(it, muted, 13, bold = true) }
        when {
            item.text == null -> Label(if (item.missing) "Not available" else "Loading…", muted)
            item.text.isBlank() -> Label("No text supplied", muted)
            else -> ChatMarkdown(item.text, session.target, expand)
        }
    }
}

@Composable
internal fun RunningSubagents(session: ChatSession, resting: MutableState<Boolean>) {
    val view = session.screen
    val running = view.agent?.subagents.orEmpty().filter { it.running }
    // Typing needs the room. Fold the list while the keyboard is up, then restore it.
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val typing = remember(keyboard) { mutableStateOf(false) }
    var open by if (keyboard) typing else resting
    // Each new round of subagents starts folded.
    LaunchedEffect(running.isEmpty()) { if (running.isEmpty()) resting.value = false }
    if (running.isEmpty()) return
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).background(panel, shape).border(1.dp, line, shape)) {
        Label((if (open) "▾ " else "▸ ") + "Running · ${running.size} subagent" + if (running.size == 1) "" else "s",
            muted, 14, modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(14.dp))
        if (open) LazyColumn(Modifier.heightIn(max = 180.dp)) {
            items(running, key = { it.sessionId }) { child ->
                HorizontalDivider(color = line)
                Row(Modifier.fillMaxWidth().clickable { session.open(child.sessionId) }.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(child.name, modifier = Modifier.weight(1f))
                    Progress(child, view)
                    Chevron()
                }
            }
        }
    }
}

/** A live, read-only conversation. Decisions stay answerable below it. */
@Composable
internal fun SubagentScreen(child: Subagent, parent: String, session: ChatSession) {
    val view = session.screen
    val pending = view.agent?.pending.orEmpty()
    var full by remember { mutableStateOf<Inspection?>(null) }
    val expand: (Inspection) -> Unit = { full = it }
    BackHandler { session.open(null) }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        SubagentHeader(child, parent, session)
        HorizontalDivider()
        BoxWithConstraints(Modifier.weight(1f)) {
            val room = maxHeight * 0.65f
            Column {
                val list = rememberLazyListState()
                val following = rememberSaveable { mutableStateOf(true) }
                val items = rememberConversation(view, child)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(Modifier.fillMaxSize().nestedScroll(followEnd(list, following)), state = list,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item("about") { Column { About(child) } }
                        if (items.isEmpty()) item("empty") { Label("No messages", muted) }
                        items(items, key = { it.key }) { ChildContent(it, session, expand) { following.value = false } }
                        item("end") { Spacer(Modifier.height(1.dp)) }
                    }
                    if (!following.value) FilledTonalButton({ following.value = true },
                        Modifier.align(Alignment.BottomEnd).padding(8.dp)) { Text("↓ Latest") }
                }
                ChatNotices(session)
                if (pending.isNotEmpty()) {
                    HorizontalDivider()
                    LazyColumn(Modifier.heightIn(max = room), contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(pending, key = { it.id }) { DecisionCard(it, session, expand) }
                    }
                }
            }
        }
    }
    full?.let { InspectionDialog(it, pending.isNotEmpty()) { full = null } }
}

@Composable
private fun SubagentHeader(child: Subagent, parent: String, session: ChatSession) {
    val view = session.screen
    var confirm by remember { mutableStateOf(false) }
    val need = view.need(child)
    val status = when {
        session.status == TerminalStatus.Lost -> "disconnected"
        !view.online -> "refreshing"
        else -> need ?: child.outcome
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ session.open(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to $parent") }
        Column(Modifier.weight(1f)) {
            Label(child.name, size = 17, bold = true)
            Label(listOfNotNull(status, child.time(), parent).joinToString(" · "), if (need == null) muted else amber, 13)
        }
        if (view.online && child.stoppable) OutlinedButton({ confirm = true }, Modifier.padding(end = 8.dp),
            enabled = view.enabled, border = BorderStroke(1.dp, palette.error),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.error),
            contentPadding = PaddingValues(horizontal = 12.dp)) { Text("■ Stop") }
    }
    if (confirm && child.stoppable) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(plain("Stop ${child.name}?")) },
        text = { Text("Only this subagent stops. The parent and other subagents keep running.") },
        confirmButton = {
            TextButton({ confirm = false; session.viewer?.stop(child.sessionId) }, enabled = view.enabled) {
                Text("Stop", color = palette.error)
            }
        }, dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}
