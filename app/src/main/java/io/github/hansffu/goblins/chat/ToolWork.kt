package io.github.hansffu.goblins.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.ui.components.Label
import io.github.hansffu.goblins.ui.theme.*

private val workKinds = setOf("thought", "tool", "plan", "subagent")

// Anchor a run to its first call. Appending a call or updating its status
// changes neither the lazy-list key nor the expansion state.
internal fun Turn.rows() = buildList {
    var i = 0
    while (i < blocks.size) {
        val first = blocks[i]
        if (first.kind !in workKinds) {
            add(TranscriptRow("block:${first.id}", this@rows, first))
            i++
        } else {
            val start = i++
            while (i < blocks.size && blocks[i].kind in workKinds) i++
            add(TranscriptRow("work:${first.id}", this@rows, work = blocks.subList(start, i)))
        }
    }
}

private fun Block.action() = title?.takeIf { it.isNotBlank() }
    ?: category?.takeIf { it.isNotBlank() } ?: kind.replaceFirstChar(Char::uppercase)

private fun Block.activity() = when (kind) {
    "thought", "plan", "subagent" -> kind
    else -> when (category?.lowercase()) {
        "execute", "command", "shell" -> "execute"
        "edit", "write" -> "edit"
        "search" -> "search"
        "read" -> "read"
        else -> "tool"
    }
}

internal fun TranscriptRow.workSummary(children: Map<String, Subagent> = emptyMap()): String {
    val active = work.mapNotNull { children[it.id] }.filter { it.running }
    val running = if (turn.active && turn.blocks.last().id == work.last().id)
        work.lastOrNull { it.id !in children && it.status in setOf("pending", "in_progress", "running", "working") }
    else null
    val counts = work.filterNot { it == running || children[it.id]?.running == true }.groupingBy { it.activity() }.eachCount()
    val done = counts.entries.joinToString(", ") { (type, n) ->
        fun count(one: String, many: String) = if (n == 1) one else "$n $many"
        when (type) {
            "thought" -> "thought"
            "execute" -> "ran " + count("a command", "commands")
            "edit" -> "edited " + count("a file", "files")
            "read" -> "read " + count("a file", "files")
            "search" -> "ran " + count("a search", "searches")
            "plan" -> "updated the plan"
            "subagent" -> "used " + count("a subagent", "subagents")
            else -> "used " + count("a tool", "tools")
        }
    }.replaceFirstChar(Char::uppercase)
    val now = listOfNotNull(running?.action(), when (active.size) {
        0 -> null
        1 -> active.single().name
        else -> "${active.size} subagents"
    }).joinToString(", ")
    return when {
        now.isEmpty() -> done
        done.isEmpty() -> "Running · $now"
        else -> "$done · now: $now"
    }
}

@Composable
internal fun ToolWork(row: TranscriptRow, session: ChatSession, expand: (Inspection) -> Unit, pause: () -> Unit) {
    val view = session.screen
    val open = row.key in view.openWork
    Column(Modifier.fillMaxWidth()) {
        Label((if (open) "▾ " else "▸ ") + row.workSummary(view.anchors), muted, 14,
            modifier = Modifier.fillMaxWidth().clickable(enabled = view.online) {
                pause()
                session.viewer?.toggleWork(row)
            }.padding(vertical = 10.dp))
        // Subagent parts only append, and a thought's block can repeat.
        if (open) row.work.forEachIndexed { i, call -> key(call.id, if (row.ranges.isEmpty()) 0 else i) {
            HorizontalDivider(color = line)
            val child = view.anchors[call.id]
            if (child != null) SubagentRow(child, session, expand, pause)
            else ToolRow(call, row.ranges.getOrNull(i), session, expand, pause)
        } }
    }
}

@Composable
private fun ToolRow(call: Block, range: TextRange?, session: ChatSession, expand: (Inspection) -> Unit, pause: () -> Unit) {
    val view = session.screen
    val show = call.id in view.expanded
    val failed = call.status == "failed"
    Row(Modifier.fillMaxWidth().clickable(enabled = view.online) {
        pause()
        session.viewer?.toggle(call.id)
    }.padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
        Label((if (show) "▾ " else "▸ ") + call.action(), if (failed) palette.error else palette.onSurface,
            14, modifier = Modifier.weight(1f))
        if (failed) Label("failed", palette.error, 13)
    }
    if (show) {
        if (call.id in view.loading && call.id !in view.details) Label("Loading…", muted)
        else if (call.id in view.missing && call.id !in view.details) Label("Not available", muted)
        else ToolDetails(view.display(call).let { if (range == null) it else it.slice(range) }, expand)
    }
}
