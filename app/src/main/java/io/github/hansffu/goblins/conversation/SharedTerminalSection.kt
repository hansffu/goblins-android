@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package io.github.hansffu.goblins.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.domain.Goblin
import io.github.hansffu.goblins.inbox.age
import io.github.hansffu.goblins.protocol.*
import io.github.hansffu.goblins.sync.validTerminalName
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*
import kotlinx.coroutines.*

internal val SessionTerminal.title get() = plain(name ?: label).ifBlank { "shell" }
internal fun SessionTerminal.author(goblin: String) =
    if (origin == SessionTerminalOrigin.HOST) "you" else plain(goblin)

@Composable
internal fun AskTakeover(label: String, dismiss: () -> Unit, open: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("$label is open somewhere else") },
        text = { Text("Detach it there and open it here? It keeps running either way.") },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
        confirmButton = { TextButton(open) { Text("Detach and open") } })
}

@Composable
internal fun SharedTerminalSection(g: Goblin, route: Profile, connection: Long, model: ConversationViewModel,
                                   navigate: (TerminalPage) -> Unit) {
    val rows = g.terminals
    val full = rows.size >= 16
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase by lifecycle.currentStateAsState()
    var creating by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    fun open(row: SessionTerminal, takeover: Boolean) {
        if (lifecycle.currentState != Lifecycle.State.RESUMED || model.terminals(route, connection) == null) return
        navigate(model.select(TerminalPage(route.entry, route.instance, route.goblin, connection, takeover), row))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label("TERMINALS · ${rows.size}", muted, 13, true, Modifier.weight(1f).semantics { heading() })
        if (full) Text("Close one first", color = amber, style = MaterialTheme.typography.bodySmall)
        TextButton({ dialog = true }, enabled = !full && !creating) { Text(if (creating) "Creating…" else "+ New") }
    }
    problem?.let { Text(it, color = amber) }
    if (rows.isNotEmpty()) Panel {
        rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider()
            key(row.id) {
                var preview by remember { mutableStateOf("") }
                LaunchedEffect(phase) {
                    preview = ""
                    if (phase == Lifecycle.State.RESUMED) {
                        val text = try {
                            model.terminals(route, connection)?.preview(row.id)
                        } catch (_: Exception) {
                            ensureActive()
                            null
                        }
                        preview = plain(text.orEmpty())
                    }
                }
                Link({
                    if (row.attached) busy = row.id else open(row, false)
                }) {
                    Icon(painterResource(R.drawable.notice_command), null, Modifier.size(22.dp), muted)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(row.title, Modifier.weight(1f, false), fontFamily = FontFamily.Monospace,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(row.id, fontFamily = FontFamily.Monospace, color = muted)
                            }
                            Label(age(System.currentTimeMillis(), row.startedAt.toLong()), muted, 12)
                        }
                        Text(preview, fontFamily = FontFamily.Monospace, color = muted, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val color = if (row.origin == SessionTerminalOrigin.HOST) lime else blue
                            Tag("BY ${row.author(g.agentName).uppercase()}", color, color.copy(alpha = .12f))
                            if (row.attached) Tag("OPEN ELSEWHERE", amber, goldTint)
                        }
                    }
                }
            }
        }
    }
    val occupied = rows.singleOrNull { it.id == busy && it.attached }
    LaunchedEffect(occupied) { if (occupied == null) busy = null }
    if (occupied != null) AskTakeover(occupied.title, { busy = null }) {
        busy = null
        open(occupied, true)
    }
    if (dialog) NewTerminal(plain(g.agentName), full, { dialog = false }) { name ->
        if (creating) return@NewTerminal
        dialog = false
        creating = true
        problem = null
        // The RPC completes on IO. Navigation must update the entry lifecycle
        // on Android main, including when Compose uses a test dispatcher.
        scope.launch(Dispatchers.Main.immediate) {
            val created = try {
                val api = model.terminals(route, connection) ?: return@launch
                api.create(name)
            } catch (failure: RpcError) {
                problem = if (failure.code == -32010) "Terminal limit reached. Close one first."
                    else "Could not create terminal."
                return@launch
            } catch (_: Exception) {
                ensureActive()
                // An unconfirmed create may have succeeded. Require a new subscription.
                model.refreshTerminals(route, connection)
                return@launch
            } finally {
                creating = false
            }
            // A navigation failure cannot change the confirmed create outcome.
            open(created, false)
        }
    }
}

@Composable
private fun NewTerminal(goblin: String, full: Boolean, dismiss: () -> Unit, create: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val valid = validTerminalName(name)
    AlertDialog(onDismissRequest = dismiss, title = { Text("New terminal") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, isError = !valid,
                    label = { Text("Name (optional)") },
                    supportingText = { Text("Start with a lowercase letter. Use up to 32 lowercase letters, digits, - or _. Avoid IDs like t1. Empty gives ‘shell’.") })
                Text("Starts a shell in $goblin's sandbox. $goblin can read this terminal and type in it, so don't type passwords here.",
                    Modifier.background(goldTint, MaterialTheme.shapes.medium).padding(12.dp), color = amber)
                if (full) Text("Close one first", color = amber)
            }
        }, dismissButton = { TextButton(dismiss) { Text("Cancel") } },
        confirmButton = { TextButton({ create(name) }, enabled = valid && !full) { Text("Create") } })
}
