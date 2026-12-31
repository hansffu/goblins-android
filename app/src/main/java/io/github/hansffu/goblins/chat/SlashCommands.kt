package io.github.hansffu.goblins.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.ui.components.Label
import io.github.hansffu.goblins.ui.components.plain
import io.github.hansffu.goblins.ui.components.safeLine
import io.github.hansffu.goblins.ui.theme.*

internal fun ChatView.suggestions(input: String): List<SlashCommand> {
    if (!online || !input.startsWith('/') || input.any(Char::isWhitespace)) return emptyList()
    val prefix = input.drop(1)
    return agent?.commands.orEmpty().filter { (name) ->
        // Never insert hidden characters or additional arguments from the server.
        name.isNotEmpty() && name.startsWith(prefix) && !name.startsWith('/') &&
            name.none(Char::isWhitespace) && safeLine(name) == name
    }
}

@Composable
internal fun CommandRow(first: SlashCommand, expanded: Boolean, pick: (SlashCommand) -> Unit, toggle: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val border = BorderStroke(1.dp, palette.outline)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface({ pick(first) }, Modifier.weight(1f), shape = shape, color = raised, border = border) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(color = lime, fontWeight = FontWeight.SemiBold)) { append("/${first.name}") }
                append("  ")
                append(plain(first.description))
            }, Modifier.padding(12.dp), color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Surface(toggle, shape = shape, color = raised, border = border) {
            Text(if (expanded) "All ▾" else "All ▴", Modifier.padding(12.dp))
        }
    }
}

@Composable
internal fun CommandList(matches: List<SlashCommand>, pick: (SlashCommand) -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp), shape = RoundedCornerShape(14.dp),
        color = panel, border = BorderStroke(1.dp, palette.outline)) {
        LazyColumn(Modifier.heightIn(max = 250.dp)) {
            items(matches) { command ->
                Surface({ pick(command) }, color = panel) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Label("/${command.name}", lime, bold = true)
                        if (command.description.isNotBlank()) Label(command.description, muted, 14)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
