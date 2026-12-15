package io.github.hansffu.goblins.home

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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.conversation.Profile
import io.github.hansffu.goblins.conversation.profile
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.hosts.AddHost
import io.github.hansffu.goblins.hosts.Hosts
import io.github.hansffu.goblins.instance
import io.github.hansffu.goblins.raids.RaidPage
import io.github.hansffu.goblins.raids.RaidTag
import io.github.hansffu.goblins.setup.Projects
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*

@Composable
internal fun HomeScreen(state: Overview, links: HomeLinks, showInbox: () -> Unit) {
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
        HomeContent(held ?: state, links, showInbox)
    }
}

@Composable
private fun HomeContent(state: Overview, links: HomeLinks, showInbox: () -> Unit) = Page {
    if (state.hosts.isEmpty()) {
        Heading("Goblins")
        NoHosts(links.onAddHost)
        return@Page
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.clip(CircleShape).background(panel).border(1.dp, line, CircleShape)
                .clickable(role = Role.Button) { links.onHosts(Hosts) }.heightIn(min = 48.dp)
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
        IconButton({ links.onProjects(Projects()) }, colors = IconButtonDefaults.iconButtonColors(
            containerColor = greenTint, contentColor = lime)) { Icon(Icons.Default.Add, "Start work") }
        IconButton({ links.onSearch(Search) }) { Icon(Icons.Default.Search, "Search") }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Heading("Goblins") }
        val count = state.waiting.size
        if (!state.loadingMailbox && count > 0) Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = showInbox),
            contentAlignment = Alignment.Center) {
            Row(Modifier.background(goldTint, CircleShape).padding(12.dp, 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Dot(amber)
                Text(if (count == 1) "1 needs you" else "$count need you", color = amber, fontSize = 14.sp)
            }
        }
    }
    if (state.connected.isEmpty()) NoConnection(state, true, links.onHosts)
    else if (state.goblins.isEmpty()) {
        Text("No Goblins running on ${state.hostNames()}")
        Action("Start work") { links.onProjects(Projects()) }
    }
    if (state.loadingMailbox) Text("Updating Inbox…", color = muted)
    for (section in state.home.raids) {
        val raid = section.raid
        Panel {
            Link({ links.onRaidPage(RaidPage(raid.id.entry, state.instance(raid.id), raid.id.remote)) }, raised,
                "Manage Raid", Modifier.semantics { heading() }) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.members), null,
                    tint = if (raid.paused) amber else lime)
                Column(Modifier.weight(1f)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Label(raid.name, bold = true, modifier = Modifier.align(Alignment.CenterVertically))
                        if (raid.paused) RaidTag(R.drawable.paused, "Paused", amber, goldTint)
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
            ProjectRows(state, section.projects, true, links.onProfile)
        }
    }
    if (state.home.independent.isNotEmpty()) Column(Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(20.dp)).background(panel).drawBehind {
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
            drawRoundRect(line, cornerRadius = CornerRadius(20.dp.toPx()), style = Stroke(2.dp.toPx(), pathEffect = dash))
        }) {
        Label("Not in a Raid", muted, 14, true, Modifier.semantics { heading() }
            .padding(start = 14.dp, end = 14.dp, top = 12.dp))
        ProjectRows(state, state.home.independent, false, links.onProfile)
    }
}

@Composable
private fun ProjectRows(state: Overview, projects: List<HomeProject>, inRaid: Boolean, onProfile: (Profile) -> Unit) {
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
        project.rows.forEach { GoblinRow(state, it, onProfile) }
    }
}

@Composable
private fun GoblinRow(state: Overview, row: HomeRow, onProfile: (Profile) -> Unit) {
    val goblin = row.goblin
    val large = LocalDensity.current.fontScale > 1.3f
    HorizontalDivider()
    Link({ onProfile(state.profile(goblin.id)) }, actionLabel = "Open Goblin") {
        if (goblin.raid != null && !large) Spacer(Modifier.width(13.dp))
        goblin.activity?.let {
            val inset = with(LocalDensity.current) { (19.sp.toDp() - 9.dp) / 2 }
            Box(Modifier.align(Alignment.Top).padding(top = inset)) { Dot(it.tint) }
        }
        Column(Modifier.weight(1f)) {
            Label(goblin.displayName, bold = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(if (goblin.raid == null) goblin.configuration else goblin.role ?: "No role", muted, 12)
                for (kind in listOfNotNull(
                    if (maxOf(row.questions, row.requests) > 1 && row.question)
                        "${row.questions} question" + if (row.questions == 1) "" else "s" else "Question".takeIf { row.question },
                    if (maxOf(row.questions, row.requests) > 1 && row.request)
                        "${row.requests} Host request" + if (row.requests == 1) "" else "s" else "Host request".takeIf { row.request }
                )) {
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

internal fun Overview.hostNames(): String {
    val names = connected.map { plain(it.entry.label) }
    return if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " and " + names.last()
}

@Composable
internal fun NoHosts(onAddHost: (AddHost) -> Unit) {
    Text("Add a Host to see its Goblins and anything waiting for you.", color = muted)
    Action("Add Host") { onAddHost(AddHost) }
}

@Composable
internal fun NoConnection(state: Overview, home: Boolean = false, onHosts: (Hosts) -> Unit) {
    if (state.hosts.any { it.connection is Connection.Connecting && (!home || !it.needsAttention) }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 3.dp,
                trackColor = MaterialTheme.colorScheme.primary.copy(alpha = .24f),
                strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
            Text("Connecting to your Hosts…")
        }
    } else {
        Text("No Servers connected")
        Action("See why on Hosts") { onHosts(Hosts) }
    }
}

internal val RequestKind.title get() = when (this) {
    RequestKind.PACKAGE -> "Package"
    RequestKind.DOCKER -> "Docker access"
    RequestKind.DEV_SHELL -> "Dev shell refresh"
    RequestKind.HOST_COMMAND -> "Host command"
    RequestKind.PORT -> "Port forward"
    RequestKind.RAID_OWNER -> "Raid owner"
}

internal fun Incompatibility.description() = when (this) {
    Incompatibility.HANDSHAKE -> R.string.invalid_handshake
    Incompatibility.INVALID_SNAPSHOT -> R.string.invalid_snapshot
    Incompatibility.SUBSCRIPTION -> R.string.subscription_required
    Incompatibility.FRAME_LIMIT -> R.string.frame_limit
    Incompatibility.INVALID_RESULT -> R.string.invalid_result
}
