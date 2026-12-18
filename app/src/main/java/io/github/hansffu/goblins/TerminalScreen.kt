package io.github.hansffu.goblins

import android.content.ClipData
import android.content.ClipboardManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.conversation.MoreMenu
import io.github.hansffu.goblins.ui.components.plain
import io.github.hansffu.goblins.ui.theme.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
internal fun TerminalScreen(name: String, host: String, activity: String, exitCode: Int?, session: TerminalSession, back: () -> Unit) {
    val status by session.status.collectAsStateWithLifecycle()
    val frame by session.frame.collectAsStateWithLifecycle()
    val error by session.error.collectAsStateWithLifecycle()
    val live = status == TerminalStatus.Live
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java)!! }
    val grid = remember(context, session) { TerminalGrid(context, session) }
    val density = LocalDensity.current
    val keyboard = WindowInsets.ime.getBottom(density) > 0
    var size by rememberSaveable { mutableFloatStateOf(11f) }
    val sp = size.roundToInt()
    val font = remember(density, sp) { TerminalFont(with(density) { sp.sp.toPx() }) }
    var showSize by remember { mutableStateOf(false) }
    var control by remember(session, live) { mutableStateOf(false) }
    var pending by remember(session, live) { mutableStateOf<String?>(null) }
    // The shell already accounts for system bars and IME. Measure inside the grid padding.
    var bounds by remember(grid) { mutableStateOf(IntSize.Zero) }
    val cols = (bounds.width / font.width).toInt()
    val rows = (bounds.height / font.height).toInt()
    LaunchedEffect(session, cols, rows) {
        if (cols == 0 || rows == 0) return@LaunchedEffect
        if (session.frame.value != null) delay(300)
        session.size(cols, rows)
    }

    val tooShort = rows in 1 until MIN_TERMINAL_ROWS
    var panned by remember(grid, tooShort) { mutableStateOf(false) }
    var hint by remember(tooShort, live) { mutableStateOf(tooShort && live) }
    LaunchedEffect(hint) {
        if (hint) {
            delay(2500)
            hint = false
        }
    }
    // Only the accepted frame changes dimensions. A refused resize leaves it untouched.
    val dimensions = frame?.let { "${it.cols} × ${it.rows}" }
    var previous by remember(session) { mutableStateOf(dimensions) }
    var resized by remember(session) { mutableStateOf(false) }
    LaunchedEffect(session, dimensions) {
        resized = previous != null && dimensions != null && previous != dimensions
        previous = dimensions
        if (resized) {
            delay(1500)
            resized = false
        }
    }
    BackHandler {
        if (keyboard) context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(grid.windowToken, 0)
        else back()
    }

    fun paste(value: String) {
        if (session.status.value != TerminalStatus.Live) return
        control = false
        grid.bottom()
        session.paste(value)
    }

    val takeover = status == TerminalStatus.TakingOver
    val returning = status == TerminalStatus.Reattaching || status == TerminalStatus.Background
    val connecting = takeover || returning || status == TerminalStatus.Connecting || status == TerminalStatus.Starting
    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text(plain(name), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val color = when (activity) {
                        "waiting for input" -> amber
                        "working" -> lime
                        else -> muted
                    }
                    Box(Modifier.size(7.dp).background(color, CircleShape))
                    Text(listOf(plain(host), activity).filter { it.isNotBlank() }.joinToString(" · "),
                        color = muted, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.background(if (live) greenTint else raised, CircleShape)
                .clickable(enabled = live) { grid.bottom(scroll = true) }.padding(10.dp, 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).border(1.dp, if (live) lime else muted, CircleShape)
                    .background(if (live) lime else Color.Transparent, CircleShape))
                Text(if (live) "Live" else if (connecting) "Connecting" else "Offline",
                    color = if (live) lime else palette.onSurface, style = MaterialTheme.typography.labelMedium)
            }
            MoreMenu { close ->
                DropdownMenuItem({ Text("Detach") }, { close(); back() }, enabled = live || connecting)
                DropdownMenuItem({ Text("Copy screen text") }, {
                    close()
                    frame?.let { clipboard.setPrimaryClip(ClipData.newPlainText("Terminal", it.screenText())) }
                }, enabled = frame != null)
                DropdownMenuItem({ Text("Font size · $sp sp") }, { close(); showSize = true })
            }
        }
        val shape = RoundedCornerShape(10.dp)
        Box(Modifier.fillMaxWidth().weight(1f).clip(shape).background(Color(0xff080b09))
            .border(1.dp, line, shape).padding(9.dp)) {
            AndroidView(factory = { grid }, modifier = Modifier.fillMaxSize().onSizeChanged { bounds = it }
                .alpha(if (status == TerminalStatus.Lost || returning) .4f else 1f)) {
                it.confirmPaste = { value -> pending = value }
                it.control = control
                it.consumeControl = { control = false }
                it.zoom = { factor -> size = (size * factor).coerceIn(9f, 16f) }
                it.onScrolled = { value -> panned = value }
                it.update(font, frame, live)
            }
            if (hint && !panned && frame?.atBottom == true) {
                Surface(Modifier.align(Alignment.TopCenter).padding(4.dp), shape = CircleShape, color = raised) {
                    Text("↓  Too short to resize · drag down for the top rows", Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
            } else if (live && resized && dimensions != null) {
                Surface(Modifier.align(Alignment.TopEnd), shape = CircleShape, color = raised) {
                    Text(dimensions, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            if (!live || !error.isNullOrBlank()) {
                Column(Modifier.align(Alignment.Center).padding(8.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!live) TerminalNotice(status, plain(name), session.confirmedExitCode ?: exitCode, session::reattach)
                    error?.takeIf { it.isNotBlank() }?.let {
                        OutlinedCard {
                            Column(Modifier.padding(12.dp)) {
                                Text("From goblins on ${plain(host)}", color = amber)
                                Text(it.take(300))
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp).height(44.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val modifiers = rememberScrollState()
            Row(Modifier.weight(1f).drawWithContent {
                drawContent()
                if (modifiers.canScrollForward) {
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, palette.background),
                        startX = this.size.width - 24.dp.toPx(), endX = this.size.width))
                }
            }.horizontalScroll(modifiers),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TerminalButton("Esc", live, 46.dp) { grid.key("Escape") }
                TerminalButton("Tab", live, 46.dp) { grid.key("Tab") }
                TerminalButton("⇧Tab", live, 54.dp) { grid.key("ShiftTab") }
                TerminalButton("Ctrl", live, 48.dp, control) { control = !control }
                TerminalButton("PgUp", live, 54.dp) { grid.key("PageUp") }
                TerminalButton("PgDn", live, 54.dp) { grid.key("PageDown") }
            }
            TerminalButton("Up", live, 40.dp) { grid.key("Up") }
            TerminalButton("Down", live, 40.dp) { grid.key("Down") }
            TerminalButton("Left", live, 40.dp) { grid.key("Left") }
            TerminalButton("Right", live, 40.dp) { grid.key("Right") }
            TerminalButton("Enter", live, 52.dp, true) { grid.key("Enter") }
        }
        if (!keyboard) {
            Spacer(Modifier.height(10.dp))
            if (takeover) OutlinedButton(back, Modifier.fillMaxWidth().height(48.dp),
                shape = MaterialTheme.shapes.large) { Text("Cancel", color = palette.onSurface) }
            else Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton({ grid.performClick() }, Modifier.weight(.48f).fillMaxHeight(), enabled = live,
                    shape = MaterialTheme.shapes.large,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = greenTint, contentColor = lime)) {
                    Icon(painterResource(R.drawable.terminal_keyboard), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Keyboard")
                }
                OutlinedButton({
                    val value = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                    if (value.contains('\n') || value.contains('\r')) pending = value
                    else if (value.isNotEmpty()) paste(value)
                }, Modifier.weight(.52f).fillMaxHeight(), enabled = live, shape = MaterialTheme.shapes.large,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.onSurface),
                    border = BorderStroke(1.dp, line)) {
                    Icon(painterResource(R.drawable.terminal_paste), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Paste")
                }
            }
        }
        Spacer(Modifier.height(if (keyboard) 8.dp else 14.dp))
    }
    pending?.let { value ->
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text("Paste ${value.lineSequence().count()} lines?") },
            confirmButton = { TextButton({ pending = null; paste(value) }) { Text("Paste") } },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } })
    }
    if (showSize) AlertDialog(onDismissRequest = { showSize = false },
        title = { Text("Font size · $sp sp") },
        text = {
            Slider(sp.toFloat(), { size = it }, valueRange = 9f..16f, steps = 6,
                colors = SliderDefaults.colors(inactiveTrackColor = line, inactiveTickColor = muted))
        },
        confirmButton = { TextButton({ showSize = false }) { Text("Done") } })
}

@Composable
private fun TerminalButton(label: String, live: Boolean, width: Dp, selected: Boolean = false, action: () -> Unit) {
    Surface(onClick = action, enabled = live, shape = RoundedCornerShape(10.dp),
        modifier = Modifier.width(width).fillMaxHeight().alpha(if (live) 1f else .38f),
        border = BorderStroke(1.dp, line), color = if (selected) greenTint else panel,
        contentColor = if (selected) lime else palette.onSurface) {
        Box(contentAlignment = Alignment.Center) {
            when (label) {
                "Enter" -> Icon(painterResource(R.drawable.terminal_return), label, Modifier.size(20.dp))
                "Up", "Down", "Left", "Right" -> {
                    val rotation = when (label) {
                        "Down" -> 180f
                        "Left" -> -90f
                        "Right" -> 90f
                        else -> 0f
                    }
                    Icon(painterResource(R.drawable.terminal_arrow), label, Modifier.size(18.dp).rotate(rotation))
                }
                else -> Text(label, maxLines = 1, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun TerminalNotice(status: TerminalStatus, name: String, exitCode: Int?, reattach: () -> Unit) {
    val message = when (status) {
        TerminalStatus.Connecting -> "Attaching to $name…"
        TerminalStatus.Starting -> "Starting…"
        TerminalStatus.Live, TerminalStatus.Busy, TerminalStatus.Taken, TerminalStatus.TakenWhileAway,
        TerminalStatus.Cancelled, TerminalStatus.Background -> return
        TerminalStatus.Reattaching -> "Reattaching…"
        TerminalStatus.TakingOver -> "Detaching it somewhere else…"
        TerminalStatus.Checking -> "Checking Terminal status…"
        TerminalStatus.Detached -> "Detached"
        TerminalStatus.Stopped -> "$name stopped" + (exitCode?.let { " (exit $it)" } ?: "")
        TerminalStatus.Restarted -> "Server restarted. Go back and reopen the Goblin."
        TerminalStatus.Lost -> "Connection lost. Check the last input before retrying."
        TerminalStatus.Unsupported -> "Cannot restore this terminal here."
        TerminalStatus.Failed -> "Could not attach to $name."
    }
    if (status == TerminalStatus.TakingOver || status == TerminalStatus.Connecting) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            CircularProgressIndicator(Modifier.size(36.dp), strokeWidth = 4.dp, trackColor = raised)
            Text(message)
            if (status == TerminalStatus.TakingOver)
                Text("Opens here as soon as it's free.", color = muted, fontSize = 13.sp)
        }
        return
    }
    Card(shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (status == TerminalStatus.Reattaching || status == TerminalStatus.Starting)
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(message)
            }
            if (status == TerminalStatus.Detached || status == TerminalStatus.Lost || status == TerminalStatus.Failed)
                TextButton(reattach) { Text("Reattach") }
        }
    }
}

private fun TerminalFrame.screenText(): String {
    val lines = Array(rows) { Array(cols) { " " } }
    for (cell in cells) if (cell.text.isNotEmpty()) lines[cell.y][cell.x] = cell.text
    return lines.joinToString("\n") { it.joinToString("").trimEnd() }.trimEnd()
}
