package io.github.hansffu.goblins

import android.content.ClipData
import android.content.ClipboardManager
import android.view.WindowManager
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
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
    var hint by remember(keyboard, live) { mutableStateOf(keyboard && live) }
    LaunchedEffect(hint) {
        if (hint) {
            delay(2500)
            hint = false
        }
    }
    var panned by remember(grid) { mutableStateOf(false) }

    // AppNavHost consumes safeDrawing, including the IME. Size against the closed window.
    val metrics = remember(context, LocalConfiguration.current) {
        context.getSystemService(WindowManager::class.java)!!.currentWindowMetrics
    }
    val insets = metrics.windowInsets.getInsets(
        android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
    )
    val width = metrics.bounds.width() - insets.left - insets.right
    val height = metrics.bounds.height() - insets.top - insets.bottom
    val cols = ((width - with(density) { 2.dp.toPx() }) / font.width).toInt().coerceAtLeast(1)
    val rows = ((height - with(density) { 150.dp.toPx() }) / font.height).toInt().coerceAtLeast(1)
    LaunchedEffect(session, cols, rows) {
        if (session.frame.value != null) delay(300)
        session.size(cols, rows)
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

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text(plain(name), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOf(plain(host), plain(activity)).filter { it.isNotBlank() }.joinToString(" · "), color = muted, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val connecting = status == TerminalStatus.Connecting || status == TerminalStatus.Starting
            Box(Modifier.size(8.dp).background(if (live) lime else if (connecting) amber else muted, CircleShape))
            Text(if (live) "Live" else if (connecting) "Connecting" else "Offline",
                Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge)
            MoreMenu { close ->
                DropdownMenuItem({ Text("Detach") }, { close(); back() }, enabled = live || connecting)
                DropdownMenuItem({ Text("Copy screen text") }, {
                    close()
                    frame?.let { clipboard.setPrimaryClip(ClipData.newPlainText("Terminal", it.screenText())) }
                }, enabled = frame != null)
                DropdownMenuItem({ Text("Font size · $sp sp") }, { close(); showSize = true })
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f).border(1.dp, muted).padding(1.dp).clipToBounds()) {
            AndroidView(factory = { grid }, modifier = Modifier.fillMaxSize()
                .alpha(if (status == TerminalStatus.Lost) .45f else 1f)) {
                it.confirmPaste = { value -> pending = value }
                it.control = control
                it.consumeControl = { control = false }
                it.zoom = { factor -> size = (size * factor).coerceIn(9f, 16f) }
                it.onScrolled = { value -> panned = value }
                it.update(font, frame, live)
            }
            if (hint && !panned && frame?.atBottom == true) {
                Surface(Modifier.align(Alignment.TopCenter).padding(4.dp), shape = MaterialTheme.shapes.small) {
                    Text("Drag down for top rows", Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            if (live && (panned || frame?.atBottom == false)) {
                FilledTonalButton({ grid.bottom(scroll = true) }, Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
                    Text("Live")
                }
            }
            if (!live || !error.isNullOrBlank()) {
                Column(Modifier.align(Alignment.TopCenter).padding(8.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!live) TerminalNotice(status, plain(name), exitCode, session::reattach, back)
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
        BoxWithConstraints(Modifier.fillMaxWidth().height(48.dp)) {
            // Leave Enter its full width. The other keys share the remaining
            // pixels, with a scrolling modifier group on narrower screens.
            val keyWidth = with(density) {
                ((constraints.maxWidth - 52.dp.roundToPx()) / 8).toDp().coerceIn(40.dp, 48.dp)
            }
            Row(Modifier.fillMaxWidth()) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    TerminalButton("Esc", live, keyWidth) { grid.key("Escape") }
                    TerminalButton("Tab", live, keyWidth) { grid.key("Tab") }
                    TerminalButton("⇧Tab", live, keyWidth) { grid.key("ShiftTab") }
                    TerminalButton("Ctrl", live, keyWidth, control) { control = !control }
                }
                TerminalButton("↑", live, keyWidth) { grid.key("Up") }
                TerminalButton("↓", live, keyWidth) { grid.key("Down") }
                TerminalButton("←", live, keyWidth) { grid.key("Left") }
                TerminalButton("→", live, keyWidth) { grid.key("Right") }
                TerminalButton("Enter", live, 52.dp) { grid.key("Enter") }
            }
        }
        if (!keyboard) Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ grid.performClick() }, enabled = live) { Text("Keyboard") }
            TextButton({
                val value = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                if (value.contains('\n') || value.contains('\r')) pending = value
                else if (value.isNotEmpty()) paste(value)
            }, enabled = live) { Text("Paste") }
        }
    }
    pending?.let { value ->
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text("Paste ${value.lineSequence().count()} lines?") },
            confirmButton = { TextButton({ pending = null; paste(value) }) { Text("Paste") } },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } })
    }
    if (showSize) AlertDialog(onDismissRequest = { showSize = false },
        title = { Text("Font size · $sp sp") },
        text = { Slider(sp.toFloat(), { size = it }, valueRange = 9f..16f, steps = 6) },
        confirmButton = { TextButton({ showSize = false }) { Text("Done") } })
}

@Composable
private fun TerminalButton(label: String, live: Boolean, width: Dp, selected: Boolean = false, action: () -> Unit) {
    TextButton(action, Modifier.width(width).height(48.dp),
        enabled = live, contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) greenTint else palette.background
        )) { Text(label, maxLines = 1, fontSize = if (label.length == 1) 18.sp else 13.sp) }
}

@Composable
private fun TerminalNotice(status: TerminalStatus, name: String, exitCode: Int?, reattach: () -> Unit, back: () -> Unit) {
    val message = when (status) {
        TerminalStatus.Connecting -> "Attaching to $name…"
        TerminalStatus.Starting -> "Starting…"
        TerminalStatus.Live -> return
        TerminalStatus.Busy -> "In use in another frontend. Detach it there first."
        TerminalStatus.Detached -> "Detached"
        TerminalStatus.Stopped -> "$name stopped" + (exitCode?.let { " (exit $it)" } ?: "")
        TerminalStatus.Restarted -> "Server restarted. Go back and reopen the Goblin."
        TerminalStatus.Lost -> "Connection lost. Check the last input before retrying."
        TerminalStatus.Unsupported -> "Cannot restore this terminal. Try Emacs."
        TerminalStatus.Failed -> "Could not attach to $name."
    }
    Card {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (status == TerminalStatus.Connecting || status == TerminalStatus.Starting)
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(message)
            }
            if (status == TerminalStatus.Detached || status == TerminalStatus.Lost || status == TerminalStatus.Failed)
                TextButton(reattach) { Text("Reattach") }
            if (status == TerminalStatus.Detached || status == TerminalStatus.Busy)
                TextButton(back) { Text("Back") }
        }
    }
}

private fun TerminalFrame.screenText(): String {
    val lines = Array(rows) { Array(cols) { " " } }
    for (cell in cells) if (cell.text.isNotEmpty()) lines[cell.y][cell.x] = cell.text
    return lines.joinToString("\n") { it.joinToString("").trimEnd() }.trimEnd()
}
