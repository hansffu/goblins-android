package io.github.hansffu.goblins.hosts

import android.content.*
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.home.description
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val ServerEntry.auth get() = if (keyAlias == null) "Tailscale SSH" else "SSH key"
private val ServerEntry.revoke get() = if (keyAlias == null)
    if (embedded) "Sign out of Tailscale in Goblins or revoke the Goblins device in Tailscale."
    else "From another device, remove this phone from your Tailscale network to revoke access."
else "From another device, remove the line marked $keyAlias from $account’s ~/.ssh/authorized_keys."

internal fun ServerEntry.trust() =
    "Unrestricted SSH can run any command as $user on $label. " +
        "This phone has full Goblins access to read and send messages, run and stop Goblins, and approve Host commands outside the Sandbox."

private fun count(n: Int) = if (n == 1) "1 Goblin" else "$n Goblins"

@Composable
private fun Status(entry: ServerEntry, state: Connection) {
    when (state) {
        is Connection.Live -> Label("Connected", lime, bold = true)
        is Connection.Connecting -> Text(if (state.slow) "Connecting is taking longer than usual" else "Connecting…")
        is Connection.Verify -> {
            Text("Tailscale SSH (tailscaled) and OpenSSH can use different keys. " +
                "Compare the full ${state.algorithm} fingerprint below with a trusted copy for ${entry.label} on port 22. " +
                "Stop if the displayed fingerprint doesn’t match your trusted copy for this SSH endpoint.")
            Text(state.fingerprint, fontFamily = FontFamily.Monospace, color = blue)
        }
        Connection.KeyChanged -> Text("SSH Host key changed. Sign-in blocked. Verify with the Host administrator before removing and adding it again.", color = amber)
        Connection.Offline -> Text("Can’t reach ${entry.label}. Check the address, your network and SSH on the Host.", color = amber)
        Connection.SignInFailed -> Text("Couldn’t sign in as ${entry.user}. " + if (entry.keyAlias == null)
            "Sign-in failed or timed out. Interactive Tailscale checks aren’t supported. Check the network and SSH policy or use a phone key, then retry manually." else
            "Check the phone key, account and authorized_keys on the Host, then retry manually.", color = amber)
        Connection.NoServer -> Text("Reached ${entry.label}, but no Goblins Server answered. Check that Goblins is installed, running and on the SSH path.", color = amber)
        is Connection.Incompatible -> {
            val reason = androidx.compose.ui.res.stringResource(state.reason.description())
            val version = state.api?.let { "Server API $it" } ?: "Server API unknown"
            Text("Incompatible · $reason. $version · App API 1. " + when {
                state.api == null || state.api == 1u -> "Check for app and Server updates."
                (state.api ?: 1u) > 1u -> "Update the app."
                else -> "Update the Server."
            }, color = amber)
        }
    }
}

@Composable
private fun NetworkButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.packageManager.getLaunchIntentForPackage("com.tailscale.ipn")
    OutlinedButton(modifier = modifier, onClick = {
        try {
            context.startActivity(app ?: Intent(Settings.ACTION_WIRELESS_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }) { Text(if (app == null) "Network settings" else "Open Tailscale") }
}

@Composable
private fun KeepConnected(store: HostsStore) {
    val context = LocalContext.current
    val background = store.background
    val running by background.running.collectAsStateWithLifecycle()
    val available by background.available.collectAsStateWithLifecycle()
    Column {
        Row(Modifier.fillMaxWidth().toggleable(running, available || running, Role.Switch) { enable ->
            if (!enable) background.stop()
            else try {
                background.start()
            } catch (_: IllegalStateException) {
                store.error.value = "Couldn’t start Keep connected. Try again while Goblins is open."
            }
        }, verticalAlignment = Alignment.CenterVertically) {
            Text("Keep connected", Modifier.weight(1f))
            Switch(running, onCheckedChange = null, enabled = available || running)
        }
        Text("Keep checking for alerts in the background. Uses more battery and shows a notification with Stop.", color = muted)
        if (!available) {
            Text("Allow notifications for Goblins and Keep connected to use this option.", color = amber)
            TextButton({
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }) { Text("Notification settings") }
        }
    }
}

@Composable
internal fun HostsScreen(
    state: Overview, back: () -> Unit, store: HostsStore, onAddHost: (AddHost) -> Unit,
    onEditHost: (EditHost) -> Unit, empty: () -> Unit,
) = Page(back, "Hosts", footer = {
    Action("Add Host") { onAddHost(AddHost) }
}) {
    val large = LocalDensity.current.fontScale > 1.3f
    val rows by store.hosts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var removing by remember { mutableStateOf<ServerEntry?>(null) }
    Text("Each Host runs its own Goblins Server. This phone connects over SSH.", color = muted)
    val tailnet by store.backend.tailnet.state.collectAsStateWithLifecycle()
    if (tailnet.canSignOut || state.hosts.any { it.entry.embedded })
        TailnetAccount(store.backend.tailnet, tailnet)
    KeepConnected(store)
    Text("Android can pause Goblins in the background. You may miss alerts until you open the app again. " +
        "Check your Inbox for anything waiting.", color = muted)
    Text(if (state.attention == 1) "1 needs attention" else "${state.attention} need attention", color = muted)
    state.hosts.forEach { host ->
        val entry = host.entry
        val last = rows?.find { it.id == entry.id }?.contact
        key(entry.id) {
            var expanded by remember { mutableStateOf(false) }
            Panel(if (host.needsAttention) goldTint else panel) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Dot(if (host.live != null) lime else amber)
                        Column(Modifier.weight(1f)) {
                            Text(plain(entry.label), fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 21.sp)
                            Text(plain(entry.account), color = muted, fontSize = 13.sp, lineHeight = 17.sp)
                            if (large && host.live != null) Status(entry, host.connection)
                        }
                        if (!large && host.live != null) Status(entry, host.connection)
                    }
                    if (host.live != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Tag(count(host.goblins.size))
                            when {
                                host.live?.mailbox == MailboxFreshness.LOADING -> Tag("Refreshing…")
                                host.waiting.isEmpty() -> Tag("0 waiting")
                                else -> Tag("${host.waiting.size} waiting", amber, goldTint)
                            }
                            Tag(entry.auth)
                        }
                    } else {
                        Tag(entry.auth)
                        Status(entry, host.connection)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(androidx.compose.ui.res.painterResource(R.drawable.notice_off), null, tint = muted)
                            Text("Notifications may be missing", color = muted)
                        }
                        Text(if (last == null) "Never connected" else
                            "Last contact ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last.time))}\nLast known · ${count(last.goblins)}" +
                                (last.waiting?.let { " · $it waiting" } ?: ""), color = muted)
                        Text("This phone can’t see its Goblins. They may still be running.")
                        if (large) {
                            Button({ store.manager.reconnect(entry.id) }, Modifier.fillMaxWidth()) { Text("Retry") }
                            if (!entry.embedded) NetworkButton(Modifier.fillMaxWidth())
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!entry.embedded) NetworkButton()
                                Button({ store.manager.reconnect(entry.id) }) { Text("Retry") }
                            }
                        }
                    }
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide details" else "Manage access") }
                    if (expanded) {
                        Text(entry.account)
                        Text(if (entry.embedded) "Built-in Tailscale" else "Phone network", color = muted)
                        Text("SSH Host key · ${entry.algorithm ?: "algorithm unknown"}\n${entry.fingerprint}", fontFamily = FontFamily.Monospace)
                        Text(entry.revoke, color = muted)
                        Row {
                            TextButton(onClick = { onEditHost(EditHost(entry.id)) }) { Text("Edit") }
                            TextButton(onClick = { removing = entry }) { Text("Remove", color = amber) }
                        }
                    }
                }
            }
        }
    }
    removing?.let { entry ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("Remove ${entry.label}?") },
            text = { Text("This removes the saved Host and its phone key, if any. " +
                "It doesn’t stop Goblins, sign out of Tailscale or revoke access on the Host. ${entry.revoke}") },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    removing = null
                    // Room runs on IO. Resume on Android main before changing the navigation lifecycle.
                    scope.launch(Dispatchers.Main.immediate) {
                        val failure = store.change(entry, null)
                        if (failure != null) store.error.value = failure
                        else if (store.manager.entries.isEmpty()) empty()
                    }
                }) { Text("Remove Host") }
            })
    }
}

@Composable
internal fun HostEditor(
    back: () -> Unit, model: HostFormViewModel,
) = Page(back, if (model.old == null) "Add Host" else "Edit Host") {
    val form by model.state.collectAsStateWithLifecycle()
    val entry = form.entry
    val context = LocalContext.current
    LaunchedEffect(form.done) { if (form.done) back() }
    val tailnet by model.tailnet.state.collectAsStateWithLifecycle()
    if (!form.saving) TailnetAccount(model.tailnet, tailnet)
    if (entry.embedded) {
        ComputerPicker(tailnet, entry.label, !form.saving) { model.edit(entry.copy(label = it)) }
        TextButton({ model.switchRoute(embedded = false) }, enabled = !form.saving) {
            Text("Enter address manually")
        }
    } else {
        if (tailnet.connected) TextButton({ model.switchRoute(embedded = true) }, enabled = !form.saving) {
            Text("Choose a Tailscale computer")
        }
        OutlinedTextField(entry.label, { model.edit(entry.copy(label = it)) }, Modifier.fillMaxWidth(),
            enabled = !form.saving, singleLine = true, label = { Text("Host") },
            supportingText = { Text("Network name or address · SSH port 22") })
    }
    OutlinedTextField(entry.user, { model.edit(entry.copy(user = it)) }, Modifier.fillMaxWidth(),
        enabled = !form.saving, singleLine = true, label = { Text("User") })
    Label("SIGN IN WITH", muted, 13, true)
    for (key in listOf(false, true)) {
        val selected = key == (entry.keyAlias != null)
        Panel(if (selected) greenTint else panel) {
            Row(Modifier.fillMaxWidth().selectable(selected, enabled = !form.saving, role = Role.RadioButton) {
                model.signIn(key)
            }.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RadioButton(selected, onClick = null)
                Column {
                    Label(if (key) "SSH key from this phone" else "Tailscale SSH", bold = true)
                    Text(if (key) "Add the public key to authorized_keys on the Host. The private key stays on this phone."
                        else "Use your tailnet identity. Requires a policy allowing sign-in without an interactive check.",
                        color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (entry.keyAlias != null && form.publicKey == null) {
        val error = form.keyError
        when {
            error != null -> Text(error, color = amber)
            model.old?.keyAlias == null -> Text("Generating a phone key…")
            else -> Text("Loading saved key…")
        }
    }
    form.publicKey?.let { public ->
        OutlinedButton(onClick = {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SSH public key", public))
        }) { Text("Copy public key") }
    }
    if (entry.valid) {
        Text(entry.trust())
        Text(entry.revoke, color = muted)
        model.old?.takeIf { it.account != entry.account || it.keyAlias != entry.keyAlias }?.let {
            Text("Changing this entry won’t revoke the previous access. ${it.revoke}", color = amber)
        }
    } else if (entry.label.isNotBlank() && entry.user.isNotBlank()) {
        Text("Enter a network name or IP address and a valid SSH account without spaces.", color = amber)
    }
    form.message?.let { Text(it, color = amber) }
    val result = form.result
    val focus = LocalFocusManager.current
    // The result changes the height of the form. Wait for the new action position.
    val action = remember { BringIntoViewRequester() }
    var placed by remember(result, form.message) { mutableStateOf(false) }
    val revealAction = Modifier.bringIntoViewRequester(action).onPlaced { placed = true }
    LaunchedEffect(result, form.message, placed) {
        if (placed && (result != null || form.message != null)) action.bringIntoView()
    }
    if (result != null) Panel(if (result is Connection.Live) greenTint else panel) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Status(entry, result)
            if (result is Connection.Live) Text("${entry.account} · ${count(result.goblins.size)}")
            if (result == Connection.Offline && !entry.embedded) NetworkButton()
        }
    }
    val ready = form.ready && (!entry.embedded || tailnet.connected)
    if (result is Connection.Verify) {
        Button(onClick = { model.check(true) }, modifier = revealAction) { Text("Fingerprint matches · Test") }
    } else {
        Row(revealAction.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { focus.clearFocus(); model.check() }, enabled = ready, modifier = Modifier.weight(1f)) {
                Text(if (result == null) "Test connection" else "Test again")
            }
            Button(onClick = model::save, enabled = result is Connection.Live && ready, modifier = Modifier.weight(1f)) {
                Text(if (model.old == null) "Add Host" else "Save changes")
            }
        }
    }
}
