package io.github.hansffu.goblins

import android.content.Context
import android.view.WindowInsetsController
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.ui.theme.*
import kotlin.math.roundToInt

@Composable
internal fun ImmersiveTerminal() {
    val window = LocalActivity.current?.window ?: return
    val controller = window.insetsController ?: return
    DisposableEffect(controller) {
        val bars = android.view.WindowInsets.Type.systemBars()
        val previous = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
        onDispose {
            controller.systemBarsBehavior = previous
            controller.show(bars)
        }
    }
}

@Composable
internal fun TerminalKeypad(
    landscape: Boolean, live: Boolean, control: Boolean, open: Boolean,
    setOpen: (Boolean) -> Unit, press: (String) -> Unit,
    keyboard: () -> Unit, paste: () -> Unit, exit: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("terminal", Context.MODE_PRIVATE) }
    var right by remember { mutableStateOf(prefs.getBoolean("right", true)) }
    var position by remember { mutableFloatStateOf(prefs.getFloat("position", .72f)) }
    if (open) {
        // The IME normally takes Back before the activity. The pad sits above both.
        val dispatcher = LocalActivity.current!!.onBackInvokedDispatcher
        DisposableEffect(dispatcher) {
            val close = OnBackInvokedCallback { setOpen(false) }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, close)
            onDispose { dispatcher.unregisterOnBackInvokedCallback(close) }
        }
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { setOpen(false) } })
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeGesturesPadding().padding(4.dp)) {
        val diameter = 52.dp
        val pixels = with(LocalDensity.current) { diameter.roundToPx() }
        val travelX = (constraints.maxWidth - pixels).coerceAtLeast(0).toFloat()
        val travelY = (constraints.maxHeight - pixels).coerceAtLeast(0).toFloat()
        var drag by remember(travelX, travelY) { mutableStateOf(Offset.Zero) }
        val x = ((if (right) travelX else 0f) + drag.x).coerceIn(0f, travelX)
        val y = (position * travelY + drag.y).coerceIn(0f, travelY)
        if (open) {
            val width = minOf(if (landscape) 420.dp else 232.dp, maxWidth - diameter - 8.dp)
            val height = minOf(maxHeight, if (landscape) 104.dp else 204.dp)
            val top = with(LocalDensity.current) {
                (y.toDp() + diameter / 2 - height / 2).coerceIn(0.dp, maxHeight - height)
            }
            Surface(Modifier.offset(if (right) maxWidth - diameter - 8.dp - width else diameter + 8.dp, top)
                .size(width, height), shape = RoundedCornerShape(18.dp), color = raised, shadowElevation = 8.dp) {
                KeyRows(landscape, live, control, press,
                    keyboard = { setOpen(false); keyboard() },
                    paste = { setOpen(false); paste() }, exit = exit)
            }
        }
        Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }.size(diameter)
            .clip(CircleShape).background(panel.copy(alpha = .88f)).border(1.dp, lime, CircleShape)
            .pointerInput(travelX, travelY) {
                detectDragGestures(
                    onDragStart = { setOpen(false) },
                    onDragCancel = { drag = Offset.Zero },
                    onDragEnd = {
                        right = (if (right) travelX else 0f) + drag.x >= travelX / 2
                        if (travelY > 0) position = (position + drag.y / travelY).coerceIn(0f, 1f)
                        prefs.edit().putBoolean("right", right).putFloat("position", position).apply()
                        drag = Offset.Zero
                    },
                ) { change, delta ->
                    change.consume()
                    drag += delta
                }
            }.clickable { setOpen(!open) }, contentAlignment = Alignment.Center) {
            Icon(if (open) Icons.Default.Close else Icons.Default.Menu,
                if (open) "Close keypad" else "Open keypad", tint = lime)
            if (live) Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(8.dp).background(lime, CircleShape))
        }
    }
}

@Composable
private fun KeyRows(
    landscape: Boolean, live: Boolean, control: Boolean, press: (String) -> Unit,
    keyboard: () -> Unit, paste: () -> Unit, exit: () -> Unit,
) {
    val rows = if (landscape) listOf(
        listOf("Esc", "Tab", "⇧Tab", "Ctrl", "PgUp", "PgDn"),
        listOf("Left", "Up", "Down", "Right", "Enter", "Keyboard", "Paste"),
    ) else listOf(
        listOf("Esc", "Tab", "⇧Tab", "Ctrl"), listOf("PgUp", "Up", "PgDn", ""),
        listOf("Left", "Down", "Right", "Enter"), listOf("Keyboard", "Paste", "Exit"),
    )
    Column(Modifier.verticalScroll(rememberScrollState()).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (row in rows) {
            Row(Modifier.fillMaxWidth().height(if (landscape) 44.dp else 45.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (label in row) {
                    Box(Modifier.weight(if (landscape && label == "Keyboard") 1.6f else 1f)) {
                        when (label) {
                            "" -> Unit
                            "Keyboard", "Paste", "Exit" -> {
                                val action = when (label) {
                                    "Keyboard" -> keyboard
                                    "Paste" -> paste
                                    else -> exit
                                }
                                val icon = when (label) {
                                    "Keyboard" -> R.drawable.terminal_keyboard
                                    "Paste" -> R.drawable.terminal_paste
                                    else -> R.drawable.terminal_fullscreen
                                }
                                Surface(onClick = action, enabled = live || label == "Exit",
                                    modifier = Modifier.fillMaxSize(), shape = RoundedCornerShape(10.dp), color = panel) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center) {
                                        Icon(painterResource(icon), null, Modifier.size(16.dp))
                                        Text(label, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1)
                                    }
                                }
                            }
                            else -> TerminalButton(label, live, 80.dp, label == "Enter" || label == "Ctrl" && control) {
                                press(label)
                            }
                        }
                    }
                }
            }
        }
    }
}
