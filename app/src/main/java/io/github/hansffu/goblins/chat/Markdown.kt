package io.github.hansffu.goblins.chat

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.sync.TerminalTarget
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*
import java.net.URI
import kotlinx.serialization.json.*

internal data class Inspection(
    val label: String, val source: String = "", val table: Boolean = false, val bitmap: ImageBitmap? = null,
)

@Composable
internal fun ChatMarkdown(body: String, target: TerminalTarget?, expand: (Inspection) -> Unit) {
    var address by remember { mutableStateOf<URI?>(null) }
    var all by rememberSaveable { mutableStateOf(false) }
    val limit = remember(body, all) { if (all) body.length else previewLimit(body) }
    val blocks = remember(body, limit) { messageBlocks(body, limit) }
    blocks.forEach { part ->
        when {
            part.language != null -> Inspectable(Inspection(part.language.ifBlank { "Code" }, part.code!!), expand)
            part.table -> Inspectable(Inspection("Table", part.text, table = true), expand)
            else -> {
                val line = part.text.trimStart()
                val indent = (part.text.length - line.length).coerceAtMost(12) * 7
                val title = line.startsWith("#")
                val images = inlineToken.findAll(line).filter { it.groupValues[1] == "!" }.toList()
                fun prose(value: String) = formattedLine(value) { address = it }
                var start = 0
                images.forEach { match ->
                    if (start < match.range.first) Text(prose(line.substring(start, match.range.first)))
                    ChatImage(match.groupValues[2], match.groupValues[3], target, expand)
                    start = match.range.last + 1
                }
                if (start < line.length) Text(prose(line.substring(start)), Modifier.padding(start = indent.dp),
                    style = if (title) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge)
            }
        }
    }
    if (limit < body.length || all) TextButton({ all = !all }) { Text(if (all) "Show less" else "Show more") }
    val handler = LocalUriHandler.current
    address?.let { uri ->
        AlertDialog(onDismissRequest = { address = null }, title = { Text("Open link?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(uri.host, fontWeight = FontWeight.Bold)
                    Text(uri.toASCIIString(), fontFamily = FontFamily.Monospace)
                }
            }, confirmButton = { TextButton({
                address = null
                runCatching { handler.openUri(uri.toASCIIString()) }
            }) { Text("Open") } }, dismissButton = { TextButton({ address = null }) { Text("Cancel") } })
    }
}

private val pretty = Json(wire) { prettyPrint = true }

@Composable
internal fun ToolDetails(block: Block, expand: (Inspection) -> Unit, decision: Boolean = false) {
    val data = block.detail as? JsonObject
    val input = data?.get("rawInput")
    val command = (input as? JsonObject)?.string("command") ?: data?.string("command")
    if (decision) {
        if (command != null) CommandBlock(command)
        if (input != null && (command == null || (input as? JsonObject)?.size != 1)) ExactBlock(input.toString())
        if (command == null && input == null) ExactBlock(block.text.ifEmpty { block.title.orEmpty() })
    } else if (input != null) Inspectable(Inspection("Input", command ?: input.toString()), expand)
    (data?.get("locations") as? JsonArray)?.forEach { location ->
        (location as? JsonObject)?.string("path")?.let { path -> ExactBlock(path) }
    }
    val output = data?.string("rawOutput") ?: data?.get("rawOutput")?.toString() ?: block.text
    if (output.isNotEmpty()) Inspectable(Inspection("Output", output), expand)
    (data?.get("content") as? JsonArray)?.forEach { element ->
        val part = element as? JsonObject ?: return@forEach
        if (part.string("type") == "diff") {
            val path = part.string("path").orEmpty()
            if (decision) ExactBlock(path) else Label(path, muted)
            val diff = buildString {
                part.string("oldText")?.lineSequence()?.forEach { appendLine("-$it") }
                part.string("newText")?.lineSequence()?.forEach { appendLine("+$it") }
            }
            Inspectable(Inspection("diff", diff), expand)
        } else (part["content"] as? JsonObject)?.string("text")?.let {
            if (it != output) Inspectable(Inspection("Output", it), expand)
        }
    }
    if (decision) {
        TextButton({ expand(Inspection("Tool details", pretty.encodeToString(Block.serializer(), block))) }) {
            Text("Full tool details")
        }
    } else if (data != null && input == null && output.isEmpty() && "content" !in data)
        Inspectable(Inspection("Details", data.toString()), expand)
}

@Composable
private fun Inspectable(item: Inspection, expand: (Inspection) -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = palette.background, border = BorderStroke(1.dp, line)) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Label(item.label, muted, 14, modifier = Modifier.weight(1f))
                Copy(item)
                IconButton({ expand(item) }) {
                    Icon(painterResource(R.drawable.terminal_fullscreen), "Expand ${item.label}", tint = muted)
                }
            }
            HorizontalDivider()
            if (item.table) DataTable(item.source, false) else Source(item, false)
        }
    }
}

@Composable
private fun Copy(item: Inspection) {
    val context = LocalContext.current
    IconButton({
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(item.label, item.source))
    }) { Icon(painterResource(R.drawable.chat_copy), if (item.table) "Copy table" else "Copy code", tint = muted) }
}

private val tokens = Regex("""("[^"\n]*"|'[^'\n]*'|//.*|# .*)|\b(fun|fn|val|var|let|const|class|def|return|if|else|for|in|true|false|null|import|use|pub|async|await)\b|\b\w+(?=\()""")

private fun highlight(raw: String, diff: Boolean) = buildAnnotatedString {
    val line = safeLine(raw.replace("\t", "    "))
    append(line)
    if (diff) {
        if (line.startsWith('+')) addStyle(SpanStyle(color = lime), 0, length)
        if (line.startsWith('-')) addStyle(SpanStyle(color = palette.error), 0, length)
    } else if (line.length < 4096) {
        for (match in tokens.findAll(line)) {
            val color = when {
                match.groups[1] != null -> lime
                match.groups[2] != null -> violet
                else -> blue
            }
            addStyle(SpanStyle(color = color), match.range.first, match.range.last + 1)
        }
    }
}

@Composable
private fun Source(item: Inspection, full: Boolean) {
    val lines = remember(item.source, full) {
        val lines = item.source.lineSequence()
        (if (full) lines else lines.take(16)).toList()
    }
    val modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp)
    val diff = item.label.lowercase() in listOf("diff", "patch")
    @Composable fun sourceLine(line: String) {
        Text(remember(line, diff) { highlight(line, diff) }, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
            softWrap = false, lineHeight = 20.sp)
    }
    if (full) LazyColumn(modifier) { items(lines) { sourceLine(it) } }
    else Column(modifier) { lines.forEach { sourceLine(it) } }
}

@Composable
private fun DataTable(source: String, full: Boolean) {
    val rows = remember(source) {
        source.lines().filterIndexed { index, _ -> index != 1 }.map { row -> row.trim().trim('|').split('|').map(::plain) }
    }
    val widths = remember(rows) {
        List(rows.maxOf { it.size }) { index ->
            (rows.maxOf { it.getOrNull(index)?.length ?: 0 } * 8 + 28).coerceIn(76, if (index == 0) 156 else 280).dp
        }
    }
    val horizontal = rememberScrollState()
    @Composable fun tableRow(cells: List<String>, header: Boolean) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            cells.forEachIndexed { i, cell ->
                val pinned = full && i == 0
                val position = if (pinned) Modifier.offset { IntOffset(horizontal.value, 0) }.zIndex(1f) else Modifier
                Text(cell, position.width(widths[i]).fillMaxHeight()
                    .background(if (header || pinned) raised else panel).padding(10.dp),
                    fontWeight = if (header) FontWeight.Bold else FontWeight.Normal, fontSize = 14.sp)
            }
        }
        HorizontalDivider()
    }
    Column(Modifier.horizontalScroll(horizontal)) {
        tableRow(rows.first(), true)
        if (full) LazyColumn { items(rows.drop(1)) { tableRow(it, false) } }
        else rows.drop(1).forEach { tableRow(it, false) }
    }
}

@Composable
internal fun InspectionDialog(item: Inspection, waiting: Boolean, close: () -> Unit) {
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = palette.background) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to chat") }
                    Label(item.label, size = 18, modifier = Modifier.weight(1f))
                    if (item.bitmap == null) Copy(item)
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        item.table -> DataTable(item.source, true)
                        item.bitmap != null -> Image(item.bitmap, item.label, Modifier.fillMaxSize())
                        else -> Source(item, true)
                    }
                }
                if (waiting) TextButton(close, Modifier.fillMaxWidth()) { Text("Decision waiting · Back to chat") }
            }
        }
    }
}
