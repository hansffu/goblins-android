package io.github.hansffu.goblins

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.domain.*

@Composable
internal fun ShellUi.HomeScreen(showInbox: () -> Unit) = Page {
    if (state.hosts.isEmpty()) {
        Heading("Goblins")
        NoHosts()
        return@Page
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.clip(CircleShape).background(panel).border(1.dp, line, CircleShape)
                .clickable(role = Role.Button) { open(Hosts) }.heightIn(min = 48.dp)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Dot(if (state.connected.isEmpty()) muted else lime)
                Text("All hosts", fontSize = 14.sp)
                state.attentionLabel()?.let { Text("· $it", color = amber, fontSize = 14.sp) }
                Chevron()
            }
        }
        IconButton({ open(Projects()) }, colors = IconButtonDefaults.iconButtonColors(
            containerColor = greenTint, contentColor = lime)) { Icon(Icons.Default.Add, "Start work") }
        IconButton({ open(Search) }) { Icon(Icons.Default.Search, "Search") }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Heading("Goblins") }
        val count = state.waiting.size
        if (count > 0) Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = showInbox),
            contentAlignment = Alignment.Center) {
            Row(Modifier.background(goldTint, CircleShape).padding(12.dp, 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Dot(amber)
                Text(if (count == 1) "1 needs you" else "$count need you", color = amber, fontSize = 14.sp)
            }
        }
    }
    if (state.connected.isEmpty()) NoConnection()
    else if (state.goblins.isEmpty()) {
        Text("No Goblins running on ${state.hostNames()}")
        Action("Start work") { open(Projects()) }
    }
    if (state.refreshing) Text("Updating Inbox…", color = muted)
    val groups = state.goblins.groupBy { it.raid }
    groups.forEach { (raid, members) ->
        if (raid != null) Panel {
            Link({ open(RaidPage(raid.id.entry, state.instance(raid.id), raid.id.remote)) }, raised) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.members), null, tint = if (raid.paused) amber else lime)
                Column(Modifier.weight(1f)) {
                    Label(raid.name, bold = true)
                    Label("${state.host(raid.id).entry.label} · ${members.size} " +
                        if (members.size == 1) "member" else "members", muted, 12)
                }
                if (raid.paused) Tag("Paused", amber, goldTint)
                else Label("Manage", lime, 13)
            }
            members.groupBy { it.project }.forEach { (project, rows) ->
                project?.let { Label(it.projectName.uppercase(), muted, 11, true, Modifier.padding(start = 44.dp, top = 10.dp, bottom = 5.dp)) }
                rows.forEach { GoblinRow(it) }
            }
        }
    }
    groups[null]?.let { rows ->
        Panel {
            Label("Not in a Raid", muted, 14, true, Modifier.padding(14.dp))
            rows.forEach { GoblinRow(it, showContext = true) }
        }
    }
}

@Composable
private fun ShellUi.GoblinRow(goblin: Goblin, showContext: Boolean = false) {
    val waiting = state.waiting.filter { it.goblin.id == goblin.id }
    HorizontalDivider()
    Link({ open(state.profile(goblin.id)) }) {
        if (!showContext) Spacer(Modifier.width(13.dp))
        if (goblin.activity != null) Dot(goblin.activity.tint)
        Column(Modifier.weight(1f)) {
            Label(goblin.agentName, bold = true)
            Label(if (showContext) goblin.context(state.host(goblin.id).entry.label)
                else goblin.role ?: goblin.configuration, muted, 12)
            if (waiting.isNotEmpty()) Label(waiting.map { if (it.request != null) "Host request" else "Conversation" }
                .distinct().joinToString(" · "), amber, 12)
        }
        ActivityLabel(goblin.activity)
    }
}

internal fun Overview.attentionLabel(): String? = when {
    attention == 0 -> null
    hosts.all { !it.needsAttention || it.connection == Connection.Offline } -> "$attention offline"
    attention == 1 -> "1 needs attention"
    else -> "$attention need attention"
}

private fun Overview.hostNames() = connected.joinToString { plain(it.entry.label) }

@Composable
private fun ShellUi.NoHosts() {
    Text("Add a Host to see its Goblins and anything waiting for you.", color = muted)
    Action("Add Host") { open(AddHost) }
}

@Composable
private fun ShellUi.NoConnection() {
    if (state.hosts.any { it.connection is Connection.Connecting && !it.needsAttention })
        Text("Connecting to your Hosts…")
    else {
        Text("No Servers connected")
        Action("Hosts") { open(Hosts) }
    }
}

internal val RequestKind.title get() = when (this) {
    RequestKind.PACKAGE -> "Package"
    RequestKind.DOCKER -> "Docker access"
    RequestKind.DEV_SHELL -> "Development shell"
    RequestKind.HOST_COMMAND -> "Host command"
    RequestKind.PORT -> "Port forward"
    RequestKind.RAID_OWNER -> "Raid owner"
}

@Composable
internal fun ShellUi.InboxScreen() = Page {
    Heading("Inbox")
    when {
        state.hosts.isEmpty() -> NoHosts()
        state.connected.isEmpty() -> NoConnection()
        state.refreshing -> Text("Updating Inbox…")
        state.waiting.isEmpty() -> Text("Nothing waiting on ${state.hostNames()}")
    }
    if (state.waiting.isNotEmpty()) Label("WAITING FOR YOU · ${state.waiting.size}", muted, 12, true)
    for (item in state.waiting) {
        val g = item.goblin
        val profile = state.profile(g.id)
        val conversation = item.conversation
        val request = item.request
        Panel(if (conversation != null) Color(0xFF211D13) else panel) {
            Link({
                if (conversation != null) open(profile.thread(conversation.id.remote))
                else open(Review(profile.entry, profile.instance, profile.goblin, checkNotNull(request).id.remote))
            }) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Label(if (request == null) "Conversation" else "Host request · ${request.kind.title}",
                        if (request == null) amber else blue, 13, true)
                    Label(g.agentName, bold = true)
                    ContextLine(g, state.host(g.id).entry.label)
                    conversation?.let { Label(it.subject.ifBlank { "Conversation" }) }
                }
            }
        }
    }
}

@Composable
internal fun ShellUi.HostsScreen() = Page("Hosts") {
    Text(if (state.attention == 1) "1 needs attention" else "${state.attention} need attention", color = muted)
    state.hosts.forEach { host ->
        Panel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(host.entry.label, bold = true)
                when (val connection = host.connection) {
                    is Connection.Live -> {
                        Label("Connected", lime)
                        val count = host.goblins.size
                        val summary = if (count == 1) "1 Goblin" else "$count Goblins"
                        Label("$summary · ${host.waiting.size} waiting", muted, 14)
                    }
                    is Connection.Incompatible -> {
                        Label("Incompatible", amber)
                        Text(androidx.compose.ui.res.stringResource(connection.reason.description()))
                    }
                    Connection.Offline -> Label("Can’t reach", amber)
                    is Connection.Connecting -> Text(if (connection.slow) "Connecting is taking longer than usual" else "Connecting…")
                }
            }
        }
    }
    Action("Add Host") { open(AddHost) }
}

private fun Incompatibility.description() = when (this) {
    Incompatibility.HANDSHAKE -> R.string.invalid_handshake
    Incompatibility.INVALID_SNAPSHOT -> R.string.invalid_snapshot
    Incompatibility.SUBSCRIPTION -> R.string.subscription_required
    Incompatibility.FRAME_LIMIT -> R.string.frame_limit
    Incompatibility.INVALID_RESULT -> R.string.invalid_result
}

@Composable
internal fun ShellUi.AddHostScreen() = Page("Add Host") {
    Text("Adding a Host is unavailable in this build.", color = muted)
}
