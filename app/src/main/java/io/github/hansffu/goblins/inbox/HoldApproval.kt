package io.github.hansffu.goblins.inbox

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import io.github.hansffu.goblins.ui.theme.muted

@Composable
internal fun HoldApproval(account: String, onHolding: (Boolean) -> Unit, approve: () -> Unit) {
    var holding by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val resumed by lifecycle.currentStateAsState()
    val focused = LocalWindowInfo.current.isWindowFocused
    val haptic = LocalHapticFeedback.current
    val latest by rememberUpdatedState(approve)
    val progress by animateFloatAsState(if (holding) 1f else 0f,
        tween(if (holding) 1500 else 100, easing = LinearEasing), label = "Hold")
    val shape = RoundedCornerShape(18.dp)
    val label = if (holding) "Keep holding…" else "Hold to approve once"
    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(shape).background(Color(0xFF40221B))
        .semantics(mergeDescendants = true) {
            role = Role.Button
            customActions = listOf(CustomAccessibilityAction("Approve once") { confirm = true; true })
        }
        .pointerInput(resumed, focused, confirm) {
            if (!focused || confirm || resumed != Lifecycle.State.RESUMED) return@pointerInput
            awaitEachGesture {
                awaitFirstDown().consume()
                holding = true
                onHolding(true)
                hint = false
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                try {
                    val ended = withTimeoutOrNull(1500L) { waitForUpOrCancellation(); true }
                    onHolding(false)
                    if (ended == null && lifecycle.currentState == Lifecycle.State.RESUMED) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        latest()
                    } else hint = true
                } finally { holding = false; onHolding(false) }
            }
        }, contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize()) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(coral))
        }
        Text(label, Modifier.padding(12.dp).background(Color(0xFF40221B), shape).padding(6.dp),
            color = Color(0xFFFFE3DA), fontWeight = FontWeight.Bold)
    }
    if (hint) Text("Hold for 1.5 s to approve", Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, color = muted)
    if (confirm && resumed == Lifecycle.State.RESUMED) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Run this command?") }, text = { Text(account) },
        confirmButton = { TextButton({ confirm = false; latest() }) { Text("Run once") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}
