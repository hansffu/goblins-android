@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package io.github.hansffu.goblins.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*

/** Tap sends to the inbox. Touch and hold offers Send or Direct, for this one message. */
@Composable
internal fun SendButton(enabled: Boolean, send: () -> Unit, direct: (() -> Unit)? = null) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Box {
        Box(Modifier.size(48.dp).clip(CircleShape)
            .background(if (enabled) lime else palette.onSurface.copy(alpha = .12f))
            .combinedClickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button,
                onClickLabel = "Send", onLongClickLabel = "Choose Send or Direct",
                onLongClick = if (direct == null) null else ({
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    menu = true
                }), onClick = send)
            .semantics {
                contentDescription = "Send"
                if (enabled && direct != null) customActions = listOf(CustomAccessibilityAction("Send direct") { direct(); true })
            },
            contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.Send, null,
                tint = if (enabled) palette.onPrimary else palette.onSurface.copy(alpha = .38f))
        }
        if (direct != null) DropdownMenu(menu && enabled, { menu = false }) {
            DropdownMenuItem({ MenuText("Send", "To the Goblin's inbox. It picks it up when it's ready.") },
                { menu = false; send() },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Send, null, tint = lime) })
            DropdownMenuItem({ MenuText("Direct", "Typed into its chat as your prompt. Runs skills only you may invoke.") },
                { menu = false; direct() },
                leadingIcon = { Icon(painterResource(R.drawable.direct), null, tint = violet) })
        }
    }
}

@Composable
private fun MenuText(title: String, detail: String) {
    Column(Modifier.widthIn(max = 260.dp).padding(vertical = 6.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(detail, color = muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun DirectTag() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(painterResource(R.drawable.direct), null, Modifier.size(14.dp), violet)
        Label("DIRECT", violet, 11, true)
    }
}

/** A direct message's reply comes in the Goblin's own chat, not here. */
@Composable
internal fun DirectHint(g: Goblin, openTerminal: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        itemVerticalAlignment = Alignment.CenterVertically) {
        Label("${g.agentName} answers in its own chat.", muted, 13)
        TextButton(openTerminal) { Text(if (g.acp) "Open chat ›" else "Open terminal ›") }
    }
}

@Composable
internal fun DirectRefused(reason: String, openTerminal: (() -> Unit)?, dismiss: (() -> Unit)?, acp: Boolean = false) {
    val error = palette.error
    Column(Modifier.fillMaxWidth().background(error.copy(alpha = .1f), RoundedCornerShape(14.dp))
        .border(1.dp, error.copy(alpha = .35f), RoundedCornerShape(14.dp)).padding(12.dp)
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Warning, null, Modifier.size(18.dp), error)
            Column {
                Text("Not delivered. Nothing was sent.", color = error, fontWeight = FontWeight.SemiBold)
                Text(plain(reason), color = palette.onSurface, style = MaterialTheme.typography.bodyMedium)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            openTerminal?.let { TextButton(it) { Text(if (acp) "Open chat" else "Open terminal") } }
            dismiss?.let { TextButton(it) { Text("Dismiss") } }
        }
    }
}

/** The agent may have it. Never send it again under a new key. */
@Composable
internal fun DirectUnconfirmed(name: String, checking: Boolean, openTerminal: (() -> Unit)?,
                               check: () -> Unit, dismiss: () -> Unit, acp: Boolean = false) {
    Column(Modifier.fillMaxWidth().background(goldTint, RoundedCornerShape(16.dp))
        .border(1.dp, amber.copy(alpha = .4f), RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("◷ ${plain(name)} may have it", color = amber, fontWeight = FontWeight.SemiBold)
        Text("Its chat took the direct message but didn't confirm in time. Look in its chat before you send it again.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            openTerminal?.let {
                Button(it, colors = ButtonDefaults.buttonColors(containerColor = amber)) { Text(if (acp) "Open chat" else "Open terminal") }
            }
            OutlinedButton(check, enabled = !checking) { Text(if (checking) "Checking…" else "Check again") }
            TextButton(dismiss) { Text("Dismiss") }
        }
        Label("Check again never sends it a second time.", muted, 12)
    }
}

/** The Goblin screen's Direct sheet. Sending opens no conversation. */
@Composable
internal fun PendingDirect(name: String, send: Send, checking: Boolean, openTerminal: (() -> Unit)?,
                            check: (Send) -> Unit, dismiss: (Send) -> Unit, acp: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DirectTag()
            Label(send.body, muted, 13)
        }
        DirectUnconfirmed(name, checking, openTerminal, { check(send) }, { dismiss(send) }, acp)
    }
}

@Composable
internal fun DirectSheet(
    g: Goblin, state: DirectSheet?, recent: List<String>, pending: List<Send>, checking: Set<ItemId>,
    openTerminal: (() -> Unit)?, send: (String) -> Unit, check: (Send) -> Unit, dismissPending: (Send) -> Unit,
    close: () -> Unit,
) {
    val sending = state is DirectSheet.Sending
    val busy by rememberUpdatedState(sending)
    // Keep the outcome in view: the sheet can't be swiped away while a message is in flight.
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !busy })
    var text by rememberSaveable { mutableStateOf((state as? DirectSheet.Refused)?.body.orEmpty()) }
    LaunchedEffect(state) {
        when (state) {
            is DirectSheet.Refused -> text = state.body
            // It has left: the unconfirmed card shows it, and sending it again could type it twice.
            DirectSheet.Unconfirmed -> text = ""
            else -> Unit
        }
    }
    val focus = remember { FocusRequester() }
    ModalBottomSheet({ if (!sending) close() }, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(painterResource(R.drawable.direct), null, tint = violet)
                Text("Direct to ${plain(g.agentName)}", Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
            }
            Text("Typed into its chat as your prompt, as if you were at the terminal. Use it for skills only you may invoke. It answers in its own chat.",
                color = muted)
            pending.forEach { PendingDirect(g.agentName, it, it.operation in checking, openTerminal, check, dismissPending, g.acp) }
            when (state) {
                DirectSheet.Taken -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("✓ Taken. ${plain(g.agentName)} answers in its own chat.", color = lime,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        openTerminal?.let { TextButton({ close(); it() }) { Text(if (g.acp) "Open chat" else "Open terminal") } }
                        TextButton(close) { Text("Done") }
                    }
                }
                is DirectSheet.Refused -> DirectRefused(state.reason, openTerminal, null, g.acp)
                else -> Unit
            }
            if (state != DirectSheet.Taken) {
                if (recent.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Label("Recent", muted, 13)
                    recent.forEach { body ->
                        OutlinedButton({ text = body; focus.requestFocus() }, enabled = !sending,
                            contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Text(plain(body), maxLines = 1, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(text, { text = it }, Modifier.weight(1f).focusRequester(focus),
                        enabled = !sending, placeholder = { Text("Direct message") }, maxLines = 4,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = violet, cursorColor = violet))
                    FilledIconButton({ send(text) }, Modifier.size(48.dp), enabled = !sending && text.isNotBlank(),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = violet,
                            contentColor = violetTint)) {
                        if (sending) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = violet)
                        else Icon(painterResource(R.drawable.direct), "Send direct")
                    }
                }
                if (sending) Label("Delivering directly… This can take up to 10 seconds.", muted, 13,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Text("Opens no conversation. The Server still records it, as a resolved conversation that stays out of your Inbox.",
                    color = muted, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
    }
}
