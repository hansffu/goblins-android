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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.domain.*

@Composable
internal fun ShellUi.HomeScreen(showInbox: () -> Unit) {
    // Keep the original routes and layout through scrolling, multi-touch and tap
    // dispatch. The destination still checks IDs against the latest live state.
    val latest by rememberUpdatedState(state)
    var held by remember { mutableStateOf<Overview?>(null) }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.pressed }) {
                        if (held == null) held = latest
                    } else held = null
                }
            }
        } finally {
            held = null
        }
    }) {
        ShellUi(held ?: state, open, back).HomeContent(showInbox)
    }
}

@Composable
private fun ShellUi.HomeContent(showInbox: () -> Unit) = Page {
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
                Dot(when {
                    state.attention > 0 -> amber
                    state.connected.size == state.hosts.size -> lime
                    else -> muted
                })
                Label("All hosts", size = 14, modifier = Modifier.weight(1f, fill = false))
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
    if (state.connected.isEmpty()) NoConnection(home = true)
    else if (state.goblins.isEmpty()) {
        Text("No Goblins running on ${state.hostNames()}")
        Action("Start work") { open(Projects()) }
    }
    if (state.refreshing) Text("Updating Inbox…", color = muted)
    for (section in state.home.raids) {
        val raid = section.raid
        Panel {
            Link({ open(RaidPage(raid.id.entry, state.instance(raid.id), raid.id.remote)) }, raised,
                "Manage Raid", Modifier.semantics { heading() }) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.members), null,
                    tint = if (raid.paused) amber else lime)
                Column(Modifier.weight(1f)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Label(raid.name, bold = true, modifier = Modifier.align(Alignment.CenterVertically))
                        if (raid.paused) Tag("Paused", amber, goldTint)
                    }
                    val count = if (section.members == 1) "1 member" else "${section.members} members"
                    if (LocalDensity.current.fontScale > 1.3f) {
                        Label(section.host.label, muted, 12)
                        Label(count, muted, 12)
                    } else Row {
                        Label(section.host.label, muted, 12, modifier = Modifier.weight(1f, fill = false))
                        Label("· $count", muted, 12, modifier = Modifier.padding(start = 4.dp))
                    }
                }
                Label("Manage", lime, 13)
            }
            ProjectRows(section.projects, inRaid = true)
        }
    }
    if (state.home.independent.isNotEmpty()) Column(Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(20.dp)).background(panel).drawBehind {
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
            drawRoundRect(line, cornerRadius = CornerRadius(20.dp.toPx()), style = Stroke(2.dp.toPx(), pathEffect = dash))
        }) {
        Label("Not in a Raid", muted, 14, true, Modifier.semantics { heading() }
            .padding(start = 14.dp, end = 14.dp, top = 12.dp))
        ProjectRows(state.home.independent, inRaid = false)
    }
}

@Composable
private fun ShellUi.ProjectRows(projects: List<HomeProject>, inRaid: Boolean) {
    val collisions = projects.groupBy { it.host.id to it.path?.projectName?.uppercase() }
    for (project in projects) {
        val path = project.path
        val short = inRaid && path != null && project.rows.any { it.goblin.hasCheckout } &&
            collisions.getValue(project.host.id to path.projectName.uppercase()).size == 1
        val inset = when {
            !inRaid -> 14.dp
            LocalDensity.current.fontScale > 1.3f -> 31.dp
            else -> 53.dp
        }
        FlowRow(Modifier.semantics(mergeDescendants = true) {
            heading()
            contentDescription = when {
                path == null && inRaid -> "Project unavailable"
                path == null -> "${plain(project.host.label)}, Project unavailable"
                !inRaid -> "${plain(project.host.label)}, ${plain(path.remote)}"
                short -> "Project ${plain(path.projectName)}"
                else -> "Project ${plain(path.remote)}"
            }
        }.padding(start = inset, end = 14.dp, top = 9.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!inRaid) Label(project.host.label, muted, 12)
            when {
                path == null -> Label("Project unavailable", muted, 12)
                short -> Label(path.projectName.uppercase(), muted, 12, true)
                else -> Text(plain(path.remote), color = muted, fontSize = 12.sp, lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
        }
        project.rows.forEach { GoblinRow(it) }
    }
}

@Composable
private fun ShellUi.GoblinRow(row: HomeRow) {
    val goblin = row.goblin
    val large = LocalDensity.current.fontScale > 1.3f
    HorizontalDivider()
    Link({ open(state.profile(goblin.id)) }, actionLabel = "Open Goblin") {
        if (goblin.raid != null && !large) Spacer(Modifier.width(13.dp))
        goblin.activity?.let {
            val inset = with(LocalDensity.current) { (19.sp.toDp() - 9.dp) / 2 }
            Box(Modifier.align(Alignment.Top).padding(top = inset)) { Dot(it.tint) }
        }
        Column(Modifier.weight(1f)) {
            Label(goblin.agentName, bold = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(if (goblin.raid == null) goblin.configuration else goblin.role ?: "No role", muted, 12)
                for (kind in listOfNotNull("Question".takeIf { row.question }, "Host request".takeIf { row.request })) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(Icons.Default.Info, null, Modifier.size(13.dp), tint = amber)
                        Label(kind, amber, 12, true)
                    }
                }
                if (row.unread) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(5.dp).background(palette.onSurface, CircleShape))
                    Label("Unread", size = 12, bold = true)
                }
            }
            if (large) ActivityLabel(goblin.activity)
        }
        if (!large) ActivityLabel(goblin.activity)
    }
}

internal fun Overview.attentionLabel(): String? = when {
    attention == 0 -> null
    hosts.all { !it.needsAttention || it.connection == Connection.Offline } -> "$attention offline"
    attention == 1 -> "1 needs attention"
    else -> "$attention need attention"
}

private fun Overview.hostNames(): String {
    val names = connected.map { plain(it.entry.label) }
    return if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()
}

@Composable
private fun ShellUi.NoHosts() {
    Text("Add a Host to see its Goblins and anything waiting for you.", color = muted)
    Action("Add Host") { open(AddHost) }
}

@Composable
private fun ShellUi.NoConnection(home: Boolean = false) {
    if (state.hosts.any { it.connection is Connection.Connecting && !it.needsAttention }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (home) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("Connecting to your Hosts…")
        }
    } else {
        Text("No Servers connected")
        Action(if (home) "See why on Hosts" else "Hosts") { open(Hosts) }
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

internal fun Incompatibility.description() = when (this) {
    Incompatibility.HANDSHAKE -> R.string.invalid_handshake
    Incompatibility.INVALID_SNAPSHOT -> R.string.invalid_snapshot
    Incompatibility.SUBSCRIPTION -> R.string.subscription_required
    Incompatibility.FRAME_LIMIT -> R.string.frame_limit
    Incompatibility.INVALID_RESULT -> R.string.invalid_result
}
