@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package io.github.hansffu.goblins.raids

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.R
import io.github.hansffu.goblins.conversation.MoreMenu
import io.github.hansffu.goblins.conversation.identity
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.inbox.age
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*

internal fun Overview.raid(entry: String, instance: String, raid: String) =
    roster(RaidPage(entry, instance, raid))?.raid

@Composable
internal fun RaidViewModel.Status(page: RaidPage) {
    val pending by unconfirmed.collectAsStateWithLifecycle()
    val ui by uiState.collectAsStateWithLifecycle()
    if (ui.busy[page] == true) Text("Waiting for the Server…", color = muted)
    else {
        ui.feedback[page]?.let { result ->
            val focus = remember { BringIntoViewRequester() }
            LaunchedEffect(result) { focus.bringIntoView() }
            Panel(raised) {
                Text(result.lines().joinToString("\n", transform = ::plain),
                    Modifier.bringIntoViewRequester(focus).padding(12.dp))
                TextButton({ dismiss(page) }) { Text("Dismiss") }
            }
        }
        pending.values.filter { it.raidOperation && it.goblin == page.id && it.instance == page.instance }
            .forEach { Text("Unconfirmed · ${plain(it.body)}", color = amber) }
    }
}

@Composable
internal fun RaidTag(icon: Int, label: String, color: Color, background: Color, description: String? = null) {
    Row(Modifier.background(background, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp)
        .semantics { if (description != null) contentDescription = description },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(painterResource(icon), null, Modifier.size(16.dp), tint = color)
        Text(plain(label), color = color, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun RaidHeader(roster: Roster, host: HostOverview, menu: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Heading(plain(roster.raid.name)) }
        menu?.invoke()
    }
    val projects = roster.members.mapNotNull { host.identity(it.id)?.project }.distinct().size
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (roster.raid.paused) RaidTag(R.drawable.paused, "Paused", amber, goldTint)
        else Tag("✓  Active", lime, greenTint)
        RaidTag(R.drawable.server, host.entry.label, blue, Color(0xFF172D3B), "Host, ${plain(host.entry.label)}")
        val count = roster.members.size
        Text("$count member${if (count == 1) "" else "s"} · $projects project${if (projects == 1) "" else "s"}",
            color = muted, fontSize = 14.sp)
    }
}

@Composable
private fun RaidTabs(activity: Boolean, members: () -> Unit, messages: () -> Unit) {
    Panel {
        Row {
            for (isActivity in listOf(false, true)) {
                val selected = isActivity == activity
                Tab(selected, if (isActivity) messages else members,
                    modifier = Modifier.weight(1f).background(if (selected) greenTint else panel),
                    selectedContentColor = lime, unselectedContentColor = muted,
                    text = { Text(if (isActivity) "Activity" else "Members") })
            }
        }
    }
}

@Composable
internal fun RaidScreen(
    state: Overview, back: () -> Unit, route: RaidPage, model: RaidViewModel,
    onActivityPage: (ActivityPage) -> Unit, onMember: (Member) -> Unit, onInvite: (Invite) -> Unit,
) = Page(back, "Raid") {
    val roster = state.roster(route)
    var prompt by remember { mutableStateOf<RaidPrompt?>(null) }
    prompt?.let { RaidDialog(it, roster, model) { prompt = null } }
    model.Status(route)
    if (roster == null) return@Page Unavailable()
    val host = state.host(route.id)
    val history = host.live?.history
    fun ask(kind: PromptKind) { prompt = RaidPrompt(roster, kind) }
    fun activity() = onActivityPage(ActivityPage(route.entry, route.instance, route.raid))
    RaidHeader(roster, host) {
        MoreMenu { close ->
            DropdownMenuItem({ Text("Dissolve", color = palette.error) }, { close(); ask(PromptKind.DISSOLVE) })
        }
    }
    if (roster.raid.paused) Panel(goldTint) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val former = roster.formerOwner?.let(host::identity)?.agentName
            val subject = former?.let { "${plain(it)}, the Raid owner," } ?: "The Raid owner"
            PausedNotice("$subject left. Members keep running but can’t message each other until you pick a new owner.")
            Button({ ask(PromptKind.PICK) }, Modifier.fillMaxWidth()) { Text("Pick a new owner") }
            Danger("Dissolve") { ask(PromptKind.DISSOLVE) }
            Danger("Stop Members") { ask(PromptKind.STOP) }
        }
    }
    RaidTabs(false, {}, ::activity)
    Panel {
        for ((index, member) in roster.members.withIndex()) {
            if (index > 0) HorizontalDivider()
            val g = host.identity(member.id)
            Link({ onMember(Member(route.entry, route.instance, route.raid, member.id.remote)) }) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(plain(member.name), fontWeight = FontWeight.SemiBold,
                            style = LocalTextStyle.current.copy(lineBreak = LineBreak.Paragraph, hyphens = Hyphens.Auto))
                        if (member.id == roster.owner) Tag("♛ Owner", lime, greenTint)
                        val creator = g?.creatorName?.takeIf { g.createdBy == member.creator && member.creator != null }
                        if (creator != null) Text("Created by ${plain(creator)}", color = muted, fontSize = 13.sp)
                        else if (member.creator == null && g?.createdBy == null && history?.invited?.contains(route.id to member.id) == true)
                            Text("Invited", color = muted, fontSize = 13.sp)
                    }
                    if (member.running) RaidActivityLabel(g?.activity) else Text("Not running", color = muted)
                    Text("${plain(g?.project?.projectName ?: "Project unavailable")} · ${plain(member.configuration)}",
                        fontSize = 14.sp, color = muted)
                    Text(member.role?.let { "Role · ${plain(it)}" } ?: "No role", color = muted, fontSize = 14.sp)
                }
            }
        }
    }
    if (!roster.raid.paused) OutlinedButton({ onInvite(Invite(route.entry, route.instance, route.raid)) },
        Modifier.fillMaxWidth().heightIn(min = 52.dp).drawBehind {
            val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
            drawRoundRect(lime, cornerRadius = CornerRadius(18.dp.toPx()),
                style = Stroke(1.dp.toPx(), pathEffect = dash))
        }, border = null) { Text("＋  "); Text("Invite to Raid") }
    history?.messages?.lastOrNull { it.raid == route.id }?.let {
        Text("Latest between Members", fontWeight = FontWeight.SemiBold)
        Panel {
            Link(::activity) {
                Column(Modifier.weight(1f)) {
                    ExchangeRow(it, roster, preview = true)
                    Text("See all in Activity", color = lime)
                }
            }
        }
    }
    if (!roster.raid.paused) Danger("Dissolve") { ask(PromptKind.DISSOLVE) }
}

@Composable
private fun ExchangeRow(message: Exchange, roster: Roster, preview: Boolean = false) {
    fun who(name: String, id: ItemId) = plain(name) + if (roster.member(id) == null) " · not a Member now" else ""
    Text("${who(message.from, message.sender)} → ${who(message.to, message.recipient)} · " +
        age(System.currentTimeMillis(), message.time), color = muted, fontSize = 14.sp)
    Text(message.body.lines().joinToString("\n", transform = ::safeLine), maxLines = if (preview) 3 else Int.MAX_VALUE,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

@Composable
internal fun RaidActivity(
    state: Overview, back: () -> Unit, route: ActivityPage, model: RaidViewModel,
    onRaidPage: (RaidPage) -> Unit,
) {
    val page = RaidPage(route.entry, route.instance, route.raid)
    val current = state.roster(page)
    var prompt by remember { mutableStateOf<RaidPrompt?>(null) }
    prompt?.let { RaidDialog(it, current, model) { prompt = null } }
    val roster = current ?: return Page(back, "Raid") { model.Status(page); Unavailable() }
    val host = state.host(page.id)
    val history = host.live?.history
    var filter by remember(route) { mutableStateOf(route.member?.let { ItemId(route.entry, it) }) }
    var expanded by remember { mutableStateOf(false) }
    val participants = linkedMapOf<ItemId, String>()
    roster.members.forEach { participants[it.id] = it.name }
    history?.messages?.filter { it.raid == page.id }?.forEach {
        participants.putIfAbsent(it.sender, it.from)
        participants.putIfAbsent(it.recipient, it.to)
    }
    fun participant(id: ItemId): String {
        val name = participants[id] ?: return "Former Member"
        val suffix = if (participants.values.count { it == name } > 1) " · …" + plain(id.remote.takeLast(6)) else ""
        return plain(name) + suffix + if (roster.member(id) == null) " · not a Member now" else ""
    }
    val messages = history?.messages.orEmpty().filter { message ->
        message.raid == page.id && filter?.let(message::involves) != false
    }
    val list = rememberLazyListState()
    LaunchedEffect(filter, history != null) {
        if (messages.isNotEmpty()) list.scrollToItem(messages.size + 1)
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Label("Raid", size = 18, bold = true)
        }
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    RaidHeader(roster, host) {
                        MoreMenu { close ->
                            DropdownMenuItem({ Text("Dissolve", color = palette.error) }, {
                                close()
                                prompt = RaidPrompt(roster, PromptKind.DISSOLVE)
                            })
                        }
                    }
                    RaidTabs(true, { onRaidPage(page) }, {})
                }
                Box {
                    OutlinedButton({ expanded = true }) {
                        Text((filter?.let(::participant) ?: "All Members") + " ▾")
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        DropdownMenuItem({ Text("All Members") }, { filter = null; expanded = false },
                            trailingIcon = if (filter == null) {{ Icon(Icons.Default.Check, "Selected") }} else null)
                        participants.keys.forEachIndexed { index, id ->
                            if (index == roster.members.size) Text("Not Members now", Modifier.padding(12.dp), color = muted, style = MaterialTheme.typography.labelSmall)
                            DropdownMenuItem({ Text(participant(id)) }, { filter = id; expanded = false },
                                trailingIcon = if (filter == id) {{ Icon(Icons.Default.Check, "Selected") }} else null)
                        }
                    }
                }
                if (history == null) Text("Activity unavailable or updating.", color = muted)
                else {
                    if (history.incomplete) Text("ⓘ  Earlier messages may be missing from Activity.", color = muted)
                    if (history.missingReplies) Text("Some replies can’t be shown because the message they answer is gone.", color = muted)
                    if (messages.isEmpty()) Text("No messages between Members yet.", color = muted)
                }
            }
            items(messages, key = { it.id }) { message ->
                Panel { Column(Modifier.padding(12.dp)) { ExchangeRow(message, roster) } }
            }
            item { Text("Read-only. To talk to a Member, open it and tap Message.", color = muted) }
        }
    }
}

@Composable
internal fun RaidActivityLabel(activity: Activity?) {
    if (activity == null || activity == Activity.UNKNOWN) Text("Status unknown", color = muted, fontSize = 13.sp)
    else ActivityLabel(activity)
}

@Composable
internal fun PausedNotice(message: String) {
    val style = MaterialTheme.typography.bodyLarge
    val density = LocalDensity.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.paused), null, tint = amber,
            modifier = Modifier.size(
                width = with(density) { (style.fontSize * 1.2f).toDp() },
                height = with(density) { style.lineHeight.toDp() }))
        Text(message, color = amber, style = style)
    }
}
