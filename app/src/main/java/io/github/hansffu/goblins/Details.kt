package io.github.hansffu.goblins

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.domain.*

@Composable
internal fun Unavailable() {
    Text("This item is unavailable. It may have changed or its Host may be disconnected.", color = muted)
}

@Composable
private fun ShellUi.Identity(g: Goblin) {
    Label(g.agentName, size = 26, bold = true)
    ContextChips(g)
    ActivityLabel(g.activity)
    Configuration(g.configuration)
}

@Composable
internal fun ShellUi.GoblinScreen(route: Profile) = Page("Goblin") {
    val host = state.host(route.entry, route.instance) ?: return@Page Unavailable()
    val g = host.goblins[ItemId(route.entry, route.goblin)] ?: return@Page Unavailable()
    Identity(g)
    g.raid?.let { Action("Raid Activity") { open(ActivityPage(route.entry, route.instance, it.id.remote)) } }
    Label("CONVERSATIONS", muted, 12, true)
    val threads = host.conversations.filter { it.goblin == g.id }
    if (host.live?.mailbox != MailboxFreshness.CURRENT) Text("Updating conversations…")
    else if (threads.isEmpty()) Text("No conversations", color = muted)
    if (threads.isNotEmpty()) Panel { threads.forEach { ConversationLink(it) } }
}

@Composable
internal fun ShellUi.ConversationScreen(route: ThreadPage) = Page("Conversation") {
    val host = state.host(route.entry, route.instance) ?: return@Page Unavailable()
    val thread = host.conversations.singleOrNull {
        it.id.remote == route.thread && it.goblin.remote == route.goblin
    } ?: return@Page if (host.live?.mailbox != MailboxFreshness.CURRENT) Text("Updating conversation…") else Unavailable()
    Label(thread.subject.ifBlank { "Conversation" }, size = 20, bold = true)
    val g = host.goblins.getValue(thread.goblin)
    ContextChips(g)
    Label(g.agentName, bold = true)
    if (thread.status == "blocking" && thread.messages.lastOrNull()?.fromHuman == true) Tag("Answered")
    Text("Message history and replies are unavailable in this build.", color = muted)
}

@Composable
internal fun ShellUi.RequestScreen(route: Review) = Page("Host request") {
    val host = state.host(route.entry, route.instance) ?: return@Page Unavailable()
    val request = host.live?.requests?.singleOrNull {
        it.id.remote == route.request && it.goblin.remote == route.goblin
    } ?: return@Page Unavailable()
    val g = host.goblins[request.goblin] ?: return@Page Unavailable()
    Label(request.kind.title, amber, 16, true)
    Label(g.agentName, size = 24, bold = true)
    ContextChips(g)
    Text(if (request.state == "pending") "Review and decisions are unavailable in this build."
        else "This Host request is no longer pending.", color = muted)
}

internal fun Overview.raid(entry: String, instance: String, raid: String) =
    host(entry, instance)?.goblins?.values?.firstOrNull { it.raid?.id?.remote == raid }?.raid

@Composable
internal fun ShellUi.RaidScreen(route: RaidPage) = Page("Raid") {
    val raid = state.raid(route.entry, route.instance, route.raid) ?: return@Page Unavailable()
    Label(raid.name, size = 26, bold = true)
    HostChip(state.host(raid.id).entry.label)
    if (raid.paused) Tag("Paused", amber, goldTint)
    Action("Activity") { open(ActivityPage(route.entry, route.instance, route.raid)) }
    Label("MEMBERS", muted, 12, true)
    Panel {
        for (g in state.goblins.filter { it.raid == raid }) {
            Link({ open(Member(route.entry, route.instance, route.raid, g.id.remote)) }) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (g.activity != null) Dot(g.activity.tint)
                        Label(g.agentName, bold = true, modifier = Modifier.weight(1f))
                        if (g.owner) Tag("Owner", amber, goldTint)
                    }
                    ContextLine(g, state.host(g.id).entry.label)
                }
            }
        }
    }
    if (!raid.paused) Action("Invite to Raid") { open(Invite(route.entry, route.instance, route.raid)) }
}

@Composable
internal fun ShellUi.RaidActivity(route: ActivityPage) = Page("Raid Activity") {
    val raid = state.raid(route.entry, route.instance, route.raid) ?: return@Page Unavailable()
    RaidChip(raid.name)
    HostChip(state.host(raid.id).entry.label)
    route.member?.let { member ->
        val g = state.goblins.singleOrNull { it.raid == raid && it.id.remote == member } ?: return@Page Unavailable()
        Label(g.agentName)
    }
    Text("Messages between Members are unavailable in this build.", color = muted)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShellUi.MemberSheet(route: Member) {
    ModalBottomSheet(onDismissRequest = back, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val host = state.host(route.entry, route.instance) ?: return@Column Unavailable()
            val g = host.goblins[ItemId(route.entry, route.goblin)]?.takeIf { it.raid?.id?.remote == route.raid }
                ?: return@Column Unavailable()
            Identity(g)
            val threads = host.conversations.filter { it.goblin == g.id }
            when (threads.size) {
                0 -> Text("Starting a conversation is unavailable in this build.", color = muted)
                1 -> Action("Message") { open(state.profile(g.id).thread(threads.single().id.remote)) }
                else -> {
                    Label("Message", bold = true)
                    threads.forEach { ConversationLink(it) }
                }
            }
            Action("View messages with Members") {
                open(ActivityPage(route.entry, route.instance, route.raid, route.goblin))
            }
        }
    }
}

@Composable
internal fun ShellUi.InviteScreen(route: Invite) = Page("Invite to Raid") {
    val raid = state.raid(route.entry, route.instance, route.raid)?.takeUnless { it.paused } ?: return@Page Unavailable()
    RaidChip(raid.name)
    HostChip(state.host(raid.id).entry.label)
    Text("Inviting existing Goblins is unavailable in this build.", color = muted)
    Action("Start a new Goblin in this Raid") { open(Projects(route.entry, route.instance, route.raid)) }
}
