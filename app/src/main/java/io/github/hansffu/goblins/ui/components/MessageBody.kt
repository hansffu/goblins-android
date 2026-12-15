package io.github.hansffu.goblins.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.ui.theme.muted
import io.github.hansffu.goblins.ui.theme.palette
import io.github.hansffu.goblins.ui.theme.raised
import java.net.URI

private val heading = Regex("""^#{1,6} +""")
private val bullet = Regex("""^[-*+] +""")

internal fun formattedLine(raw: String, confirm: (URI) -> Unit) = buildAnnotatedString {
    val title = heading.containsMatchIn(raw)
    val line = when {
        title -> raw.replaceFirst(heading, "")
        raw.startsWith("> ") -> "│ " + raw.drop(2)
        else -> raw.replaceFirst(bullet, "• ")
    }
    var start = 0
    for (match in inlineToken.findAll(line)) {
        append(safeLine(line.substring(start, match.range.first)))
        val parts = match.groupValues
        when {
            match.groups[3] != null -> {
                val uri = webAddress(parts[3])
                if (uri == null) append(safeLine(match.value))
                else {
                    val image = parts[1] == "!"
                    val label = if (image) "Image from ${uri.host} · Tap to load" else plain(parts[2]).ifEmpty { parts[3] }
                    val style = SpanStyle(textDecoration = TextDecoration.Underline,
                        background = if (image) raised else androidx.compose.ui.graphics.Color.Unspecified)
                    withLink(LinkAnnotation.Clickable(parts[3], TextLinkStyles(style)) { confirm(uri) }) {
                        append(label)
                        if (!image && label != parts[3]) withStyle(SpanStyle(color = muted)) { append(" (${uri.host})") }
                    }
                }
            }
            match.groups[4] != null -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = raised)) {
                append(safeLine(parts[4]))
            }
            match.groups[5] != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(safeLine(parts[5])) }
            else -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(safeLine(parts[6])) }
        }
        start = match.range.last + 1
    }
    append(safeLine(line.substring(start)))
    if (title) addStyle(SpanStyle(fontWeight = FontWeight.Bold), 0, length)
}

@Composable
private fun MonospaceBlock(text: String) {
    val display = text.removeSuffix("\n").lineSequence().joinToString("\n") { safeLine(it.replace("\t", "    ")) }
    Text(display, Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, softWrap = false)
}

@Composable
private fun CodeBlock(language: String, display: String, code: String) {
    val context = LocalContext.current
    Surface(color = palette.background) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(language.ifBlank { "Code" }, muted, 13, modifier = Modifier.weight(1f))
                IconButton({
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Code", code))
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                }, Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.chat_copy), "Copy code", tint = muted)
                }
            }
            MonospaceBlock(display)
        }
    }
}

@Composable
internal fun MessageBody(body: String) {
    var expanded by remember(body) { mutableStateOf(false) }
    var address by remember(body) { mutableStateOf<URI?>(null) }
    val handler = LocalUriHandler.current
    val preview = remember(body) { previewLimit(body) }
    val blocks = remember(body, expanded) { messageBlocks(body, if (expanded) body.length else preview) }
    blocks.forEach { block ->
        when {
            block.language != null -> CodeBlock(block.language, block.text, requireNotNull(block.code))
            block.table -> MonospaceBlock(block.text)
            else -> Text(formattedLine(block.text) { address = it })
        }
    }
    if (preview < body.length) TextButton({ expanded = !expanded }) { Text(if (expanded) "Show less" else "Show more") }
    address?.let { uri ->
        AlertDialog(onDismissRequest = { address = null }, title = { Text("Open link?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(uri.host, fontWeight = FontWeight.Bold)
                    Text(uri.toASCIIString(), fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = { TextButton({ address = null; runCatching { handler.openUri(uri.toASCIIString()) } }) { Text("Open") } },
            dismissButton = { TextButton({ address = null }) { Text("Cancel") } })
    }
}
