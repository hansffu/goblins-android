package io.github.hansffu.goblins

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hansffu.goblins.domain.*

@Composable
internal fun ShellUi.RequestScreen(route: Review, model: InboxModel) {
    val host = state.host(route.entry, route.instance)
    val id = ItemId(route.entry, route.goblin)
    val g = host?.goblins?.get(id)
    val r = host?.live?.requests?.singleOrNull { it.id.remote == route.request && it.goblin == id }
    val pending by model.manager.unconfirmed.collectAsState()
    val oldKey = CardKey(route.instance, id, ItemId(route.entry, route.request), route.approval)
    val unknown = pending.values.firstOrNull { it.goblin == id && it.target == route.request &&
        it.decision != null && it.approval == route.approval }
    var holding by remember(route) { mutableStateOf(false) }
    val large = LocalDensity.current.fontScale >= 1.5f
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 12.dp)) {
            IconButton(back) { Icon(Icons.Default.Close, "Close") }
            Text("Host request", Modifier.weight(1f).semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            if (!large && host != null) Text(host.entry.label, Modifier.weight(1f), color = muted, fontSize = 14.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.End, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (route.approval.isNullOrBlank() || r == null || g == null || route.approval != r.approval) {
            val interrupted = remember(route) { holding }
            val saved = state.hosts.singleOrNull { it.entry.id == route.entry }
            val reconnecting = !route.approval.isNullOrBlank() &&
                (saved?.connection == Connection.Offline || saved?.connection is Connection.Connecting)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(when {
                    route.approval.isNullOrBlank() -> "Open this request from Inbox to check its details."
                    saved == null -> "This Host is no longer saved."
                    reconnecting -> "Lost contact with ${saved.entry.label}. This request comes back when it reconnects."
                    saved.live == null -> "Can’t connect to ${saved.entry.label}. Check Hosts for details."
                    host == null -> "The Server on ${saved.entry.label} restarted. Open this request again from Inbox."
                    g == null -> "Goblin stopped or unavailable. This request can no longer be reviewed."
                    r == null -> "Request unavailable. The Server no longer lists it."
                    else -> "A new request replaced this one. Review it in Inbox."
                })
                when {
                    model.busy[oldKey] != null -> Text(model.busy[oldKey].orEmpty())
                    unknown != null -> Text("◷ Decision not confirmed yet", color = muted)
                    interrupted && oldKey !in model.confirmed -> Text("Hold cancelled. Nothing was sent.")
                }
                if (reconnecting) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TrackedRing()
                    Text("Reconnecting…", color = muted)
                } else OutlinedButton(back, Modifier.heightIn(min = 48.dp)) { Text("Back to Inbox") }
            }
            return@Column
        }
        val item = WaitingItem(g, request = r)
        val key = state.keyOf(item)
        val context = r.context(g)
        val first = remember(route) { r to context }
        val changed = (first.first != r || first.second != context) && r.approved == null && r.state == "pending"
        val busy = model.busy[key]
        val local = model.confirmed[key]
        val canAct = r.decidable && !route.history && g.project != null && unknown == null && busy == null && local == null
        val name = plain(g.agentName)
        val account = host.entry
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (changed) {
                val interrupted = remember(r, context) { holding }
                Text("ⓘ This request changed. Check it again before deciding." +
                    if (interrupted) " Hold cancelled. Nothing was sent." else "",
                    Modifier.fillMaxWidth().border(1.dp, line, RoundedCornerShape(12.dp)).padding(12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite })
            }
            RequestDetails(g, account, r)
            if (canAct) Text("ⓘ $name won’t be told why you deny this. You can message it afterwards.", color = muted,
                fontSize = 14.sp, lineHeight = 19.sp)
            model.errors[key]?.let { Text(it, color = coral) }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            key(r, context, account.account) {
                when {
                    busy != null -> Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) { TrackedRing(); Text(busy) }
                    r.approved != null -> {
                        val approved = r.approved == true
                        val title = if (approved) "Approved" else "Denied"
                        val here = local == approved
                        Text(when {
                            route.history -> title
                            !here -> "ⓘ Already decided · $title"
                            approved -> "✓ Approved"
                            else -> "✕ Denied"
                        }, color = if (approved) lime else palette.onSurface, fontWeight = FontWeight.Bold)
                        if (approved) Progress(route, r, here, model)
                        else if (here && !route.history) {
                            Text("$name wasn’t told why.", color = muted, fontSize = 13.sp)
                            TextButton({ open(NewThread(route.entry, route.instance, route.goblin, r.kind.title)) }) {
                                Text("Tell $name why ›")
                            }
                            Text("Opens a new conversation. Nothing is sent until you tap Send.",
                                color = muted, fontSize = 13.sp, lineHeight = 17.sp)
                        }
                    }
                    r.state in setOf("withdrawn", "expired") -> Text("Withdrawn. The request ended without a decision.")
                    unknown != null -> {
                        Text(if (unknown.decision == true) "◷ Approval sent, not confirmed yet" else "◷ Denial sent, not confirmed yet",
                            color = muted)
                        if (r.state == "pending") Text("The request still shows as waiting.", color = muted)
                    }
                    canAct -> {
                        fun decide(approve: Boolean) = model.submit(key, item, approve = approve, reviewed = true)
                        if (r.kind == RequestKind.HOST_COMMAND) {
                            HoldApproval("On ${account.label} as ${account.user}", { holding = it }) { decide(true) }
                            OutlinedButton({ decide(false) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Deny") }
                        } else if (large) {
                            Button({ decide(true) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Approve") }
                            OutlinedButton({ decide(false) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Deny") }
                        } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton({ decide(false) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Deny") }
                            Button({ decide(true) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Approve") }
                        }
                    }
                    r.kind == RequestKind.RAID_OWNER -> Text("Use the Raid controls on another Client.")
                    else -> Text("Can’t decide here. Request details or context are unavailable.")
                }
            }
        }
    }
}

@Composable
private fun Progress(route: Review, r: HostRequest, here: Boolean, model: InboxModel) {
    val result by produceState<CommandResult?>(null, r) {
        if (r.kind == RequestKind.HOST_COMMAND) value = model.manager.commandResult(route.instance, r)
    }
    val job = result
    val progress = when {
        job?.signal != null -> "Failed · signal ${job.signal}"
        job?.exit == 0 -> "Finished · exit 0"
        job?.exit != null -> "Failed · exit ${job.exit}"
        r.state in setOf("failed", "error") -> "Failed"
        r.state == "cancelled" -> "Cancelled"
        r.kind == RequestKind.HOST_COMMAND && r.state == "running" -> "Running…"
        r.kind == RequestKind.PORT && (here || r.state == "ready") -> "Port forward committed"
        r.kind == RequestKind.PACKAGE && r.state == "ready" -> "Package available"
        else -> "Progress unavailable"
    }
    val failed = progress.startsWith("Failed")
    Text(if (failed) "⚠ $progress" else progress, color = if (failed) palette.error else muted)
}

@Composable
private fun Fact(label: String, value: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = muted, fontSize = 14.sp)
        value()
    }
}

@Composable
private fun ShellUi.RequestDetails(g: Goblin, host: ServerEntry, r: HostRequest) {
    val name = plain(g.agentName)
    val command = r.kind == RequestKind.HOST_COMMAND
    val symbol = when (r.kind) {
        RequestKind.PACKAGE -> "◇"
        RequestKind.PORT -> "↗"
        RequestKind.HOST_COMMAND -> ">_"
        RequestKind.DEV_SHELL -> "↻"
        RequestKind.DOCKER -> "▦"
        RequestKind.RAID_OWNER -> "♙"
    }
    Text("$symbol  ${r.kind.title.uppercase()}", color = if (command) coral else muted, fontWeight = FontWeight.Bold,
        fontSize = 13.sp)
    val ask = when (r.kind) {
        RequestKind.HOST_COMMAND -> "run a command on ${host.label}"
        RequestKind.PACKAGE -> "install a package"
        RequestKind.PORT -> r.port?.let { "forward port ${it.destination}" } ?: "forward a port"
        RequestKind.DOCKER -> "use Docker on ${host.label}"
        RequestKind.DEV_SHELL -> "refresh the dev shell for ${plain(g.project?.projectName.orEmpty())}"
        RequestKind.RAID_OWNER -> "change Raid ownership"
    }
    Text("$name wants to $ask", fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
    ChatContext(g)
    if (command) {
        Text("⚠ This runs on ${host.label} as ${host.user}, outside the Sandbox. Check the exact command before you approve.",
            Modifier.fillMaxWidth().background(Color(0xFF321C16), RoundedCornerShape(14.dp)).padding(14.dp), color = Color(0xFFFFCCBD))
        r.command?.let { cmd ->
            CommandBlock(r.detail)
            Fact("Runs as") { Text("${host.user} on ${host.label}") }
            Fact("Directory") {
                if (cmd.directory.all { it.code in 32..126 } &&
                    cmd.directory == cmd.directory.trim() && !cmd.directory.contains("  "))
                    Text(cmd.directory, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                else ExactBlock(cmd.directory)
            }
            Fact("Timeout") { Text(plain(cmd.timeout).replace(Regex("([0-9])([a-zA-Z])"), "$1 $2")) }
            if (cmd.environment.isNotEmpty()) {
                Text("Environment", color = muted)
                cmd.environment.forEach { ExactBlock(it) }
            }
        }
    } else {
        when (r.kind) {
            RequestKind.DOCKER -> Text("The Sandbox can then use the Scope’s Docker engine" +
                (g.scope?.let { " (${plain(it)})" } ?: "") + ".")
            RequestKind.DEV_SHELL -> Text("This changes the tools and environment in the Sandbox.")
            RequestKind.PORT -> r.port?.let {
                Fact("From") { Text("${host.label} ${it.source}") }
                Fact("To") { Text("Sandbox :${it.destination}") }
            }
            else -> Unit
        }
        if (r.detail.isNotBlank() && r.kind !in setOf(RequestKind.DOCKER, RequestKind.PORT)) {
            if (r.kind == RequestKind.PACKAGE) ExactBlock(r.detail) else Text(plain(r.detail))
        }
        if (r.extra.isNotBlank()) Panel { Text(r.extra.lines().joinToString("\n", transform = ::safeLine), Modifier.padding(12.dp), color = muted) }
    }
    Text("Reason given by $name · unverified", color = muted, fontSize = 14.sp)
    Panel { Text(plain(r.reason).ifBlank { "No reason given" }, Modifier.padding(14.dp)) }
}
