package io.github.hansffu.goblins.hosts

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TailnetAccount(tailnet: Tailnet, state: TailnetState) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun authorize(signOut: Boolean) {
        busy = true
        failure = null
        scope.launch {
            try {
                if (signOut) tailnet.signOut()
                else {
                    tailnet.signIn()?.let { url ->
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                            .addCategory(Intent.CATEGORY_BROWSABLE))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = if (signOut) "Couldn’t sign out. Check your connection and retry."
                    else "Couldn’t open Tailscale sign-in. Check your connection and browser, then retry."
            } finally {
                busy = false
            }
        }
    }

    Column {
        state.account?.let { Text("Tailscale · $it", color = muted) }
        state.message?.let { Text(it, color = muted) }
        failure?.let { Text(it, color = amber) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.canSignIn) OutlinedButton({ authorize(false) }, enabled = !busy) {
                Text(if (busy) "Please wait…" else "Sign in to Tailscale")
            }
            if (state.canSignOut) TextButton({ confirming = true }, enabled = !busy) { Text("Sign out") }
        }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Sign out of Tailscale?") },
        text = { Text("All Hosts using the built-in Tailscale connection will disconnect. Saved Hosts and SSH keys stay on this phone.") },
        confirmButton = { Button({ confirming = false; authorize(true) }) { Text("Sign out of Tailscale") } },
        dismissButton = { TextButton({ confirming = false }) { Text("Cancel") } },
    )
}

@Composable
internal fun ComputerPicker(state: TailnetState, selected: String, enabled: Boolean, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val peers = state.computers
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth(), enabled = enabled && peers.isNotEmpty()) {
            Text(selected.ifEmpty { "Select computer" }, Modifier.weight(1f))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded, { expanded = false }, Modifier.heightIn(max = 360.dp)) {
            for (peer in peers) DropdownMenuItem(
                text = { Text(peer.name) },
                trailingIcon = { Text(if (peer.online) "Online" else "Offline", color = if (peer.online) lime else muted) },
                onClick = { expanded = false; choose(peer.name) },
            )
        }
    }
    if (state.connected && peers.isEmpty()) Text("No computers visible. Check your Tailscale access.", color = muted)
}
