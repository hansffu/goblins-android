package io.github.hansffu.goblins.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.ui.theme.amber
import io.github.hansffu.goblins.ui.theme.goldTint
import io.github.hansffu.goblins.ui.theme.muted

internal data class VisibleLine(val text: AnnotatedString, val spoken: String, val count: Int)

internal fun visibleLine(raw: String): VisibleLine {
    val spoken = StringBuilder()
    var count = 0
    val text = buildAnnotatedString {
        var index = 0
        while (index < raw.length) {
            val cp = raw.codePointAt(index)
            val code by lazy { "U+" + cp.toString(16).uppercase().padStart(4, '0') }
            val token = when {
                cp == 9 -> "⇥"
                cp == 32 && (index == 0 || index == raw.lastIndex ||
                    raw[index - 1] == ' ' || raw[index + 1] == ' ') -> "·"
                cp !in 32..126 -> code
                else -> null
            }
            if (token == null) {
                append(raw[index])
                spoken.append(raw[index])
            } else {
                var run = 1
                if (cp == 32) while (raw.getOrNull(index + run) == ' ') run++
                val name = when (cp) {
                    9 -> "tab"
                    27 -> "escape, control character"
                    32 -> if (run == 1) "space" else "$run spaces"
                    0x200B -> "zero-width space, $code"
                    0x0430 -> "Cyrillic a, looks like Latin a, $code"
                    else -> "${Character.getName(cp) ?: "character"}, $code"
                }
                spoken.append(", $name, ")
                count += run
                repeat(run) { withStyle(SpanStyle(color = amber, background = goldTint)) { append("⟦$token⟧") } }
                index += run - 1
            }
            index += Character.charCount(cp)
        }
    }
    return VisibleLine(text, spoken.toString(), count)
}

@Composable
internal fun ExactBlock(raw: String, command: Boolean = false) {
    val lines = remember(raw) { raw.split('\n').map(::visibleLine) }
    val count = lines.sumOf { it.count }
    val style = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 15.sp,
        lineHeight = 21.sp, textDirection = TextDirection.Ltr)
    Column(Modifier.fillMaxWidth().background(Color(0xFF090D0A), RoundedCornerShape(12.dp)).padding(12.dp)
        .clearAndSetSemantics {
            contentDescription = lines.joinToString(", new line, ") { it.spoken }
        }) {
        lines.forEachIndexed { index, line ->
            Row {
                if (lines.size > 1) Text("${index + 1} ", color = muted, style = style)
                else if (command) Text("$ ", color = muted, style = style)
                Text(line.text, Modifier.weight(1f), style = style)
            }
        }
    }
    if (count > 0) Text("⚠ $count hidden or non-ASCII character${if (count == 1) "" else "s"} marked above", color = amber, fontSize = 13.sp)
}

@Composable
internal fun CommandBlock(raw: String) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Command", Modifier.weight(1f), color = muted)
        IconButton({
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Command", raw))
        }) { Icon(androidx.compose.ui.res.painterResource(R.drawable.chat_copy), "Copy command", tint = muted) }
    }
    ExactBlock(raw, true)
}
