package io.github.hansffu.goblins

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.dp
import java.net.URI

// Parse a deliberately small, non-nesting subset. Never pass incoming markup to a WebView.
private val inlineStyle = Regex("""\*\*([^*]+)\*\*|`([^`]+)`|\*([^*]+)\*""")
private val link = Regex("""(!?)\[([^\]]*)\]\((https?://[^\s)]+)\)""")

@Composable
internal fun MessageBody(body: String) {
    var expanded by remember(body) { mutableStateOf(false) }
    var address by remember { mutableStateOf<URI?>(null) }
    val clipboard = LocalClipboardManager.current
    val handler = LocalUriHandler.current
    val text = if (expanded) body else body.take(4000)
    text.split("```").forEachIndexed { index, fragment ->
        if (index % 2 == 1) {
            val code = fragment.substringAfter('\n', fragment)
            Surface(color = palette.background) {
                Column(Modifier.fillMaxWidth().padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(fragment.substringBefore('\n', ""), muted, 13, modifier = Modifier.weight(1f))
                        IconButton({ clipboard.setText(AnnotatedString(code)) }) {
                            Icon(painterResource(R.drawable.chat_copy), "Copy code", tint = muted)
                        }
                    }
                    Text(code.lineSequence().joinToString("\n", transform = ::safeLine), Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace)
                }
            }
        } else fragment.lines().forEach { raw ->
            val line = safeLine(raw)
            val match = link.matchEntire(raw)
            val uri = match?.let { runCatching { URI(it.groupValues[3]) }.getOrNull() }
            when {
                match != null && uri?.host != null && uri.rawUserInfo == null ->
                    if (match.groupValues[1] == "!") Text("Image from ${uri.host} · not loaded")
                    else Text(buildAnnotatedString {
                        withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(plain(match.groupValues[2])) }
                        withStyle(SpanStyle(color = muted)) { append(" (${uri.host})") }
                    }, Modifier.clickable { address = uri }.padding(vertical = 12.dp))
                line.isNotEmpty() -> Text(buildAnnotatedString {
                    var start = 0
                    inlineStyle.findAll(line).forEach {
                        append(line.substring(start, it.range.first))
                        val style = when {
                            it.groups[1] != null -> SpanStyle(fontWeight = FontWeight.Bold)
                            it.groups[2] != null -> SpanStyle(fontFamily = FontFamily.Monospace, background = raised)
                            else -> SpanStyle(fontStyle = FontStyle.Italic)
                        }
                        withStyle(style) { append(it.groupValues.drop(1).first(String::isNotEmpty)) }
                        start = it.range.last + 1
                    }
                    append(line.substring(start))
                })
            }
        }
    }
    if (!expanded && text.length < body.length) TextButton({ expanded = true }) { Text("Show more") }
    address?.let { uri ->
        AlertDialog(onDismissRequest = { address = null }, title = { Text("Open ${uri.host}?") },
            text = { Text(uri.toASCIIString(), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ address = null; runCatching { handler.openUri(uri.toASCIIString()) } }) { Text("Open") } },
            dismissButton = { TextButton({ address = null }) { Text("Cancel") } })
    }
}
