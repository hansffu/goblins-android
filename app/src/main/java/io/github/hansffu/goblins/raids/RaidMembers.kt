@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package io.github.hansffu.goblins.raids

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.conversation.NewThread
import io.github.hansffu.goblins.conversation.ThreadPage
import io.github.hansffu.goblins.conversation.profile
import io.github.hansffu.goblins.conversation.thread
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.home.ConversationLink
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.setup.Projects
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*

@Composable
internal fun RolePicker(roster: Roster?, value: String, optional: Boolean = false, change: (String) -> Unit) {
    val roles = roster?.members.orEmpty().mapNotNull { it.role }.distinct()
    var custom by remember { mutableStateOf(optional && value.isNotEmpty() && value !in roles) }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (if (optional) listOf("") + roles else roles).forEach { role ->
            FilterChip(!custom && role == value, { custom = false; change(role) }, { Text(if (role.isEmpty()) "No role" else plain(role)) },
                leadingIcon = if (!custom && role == value) {{ Icon(Icons.Default.Check, "Selected") }} else null,
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = greenTint, selectedLabelColor = lime))
        }
        FilterChip(custom, { custom = true; change("") }, { Text("+ New role") })
    }
    if (custom) OutlinedTextField(value, change, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("New role") }, isError = value.isNotEmpty() && !rolePattern.matches(value),
        supportingText = { Text("Start with a–z. Use a–z, 0–9 or hyphens, up to 32 characters.") })
}

@Composable
internal fun MemberSheet(
    state: Overview, back: () -> Unit, route: Member, model: RaidViewModel,
    onThreadPage: (ThreadPage) -> Unit, onNewThread: (NewThread) -> Unit,
    onActivityPage: (ActivityPage) -> Unit,
) {
    val ui by model.uiState.collectAsStateWithLifecycle()
    val page = RaidPage(route.entry, route.instance, route.raid)
    val roster = state.roster(page)
    var prompt by remember { mutableStateOf<RaidPrompt?>(null) }
    ModalBottomSheet(onDismissRequest = back, containerColor = panel, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        prompt?.let { RaidDialog(it, roster, model) { prompt = null } }
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            model.Status(page)
            val host = state.host(route.entry, route.instance) ?: return@Column Unavailable()
            val g = host.goblins[ItemId(route.entry, route.goblin)] ?: return@Column Unavailable()
            if (roster == null || g.raid != roster.raid || roster.member(g.id) == null) return@Column Unavailable()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(plain(g.agentName), style = MaterialTheme.typography.headlineSmall)
                if (g.owner) Tag("♛ Owner", lime, greenTint)
            }
            RaidActivityLabel(g.activity)
            Text(g.context(host.entry.label), color = muted)
            Configuration(g.configuration)
            val threads = host.conversations.filter { it.goblin == g.id }
            if (threads.size <= 1) Button({
                val thread = threads.singleOrNull()
                if (thread != null) onThreadPage(state.profile(g.id).thread(thread.id.remote))
                else onNewThread(NewThread(route.entry, route.instance, route.goblin))
            }, Modifier.fillMaxWidth()) { Text("Message") }
            else {
                Text("Message", fontWeight = FontWeight.Bold)
                threads.forEach { ConversationLink(state, it, onThreadPage) }
            }
            if (threads.isNotEmpty()) TextButton({ onNewThread(NewThread(route.entry, route.instance, route.goblin)) }) {
                Text("New conversation")
            }
            Text("Role", fontWeight = FontWeight.Bold)
            RoleHelp()
            key(roster) {
                var value by remember { mutableStateOf(g.role.orEmpty()) }
                RolePicker(roster, value) { value = it }
                if (value != g.role.orEmpty()) Button({ model.apply(roster, RaidAction.Role(g.id, value)) },
                    enabled = rolePattern.matches(value) && ui.busy[page] != true) { Text("Save role") }
            }
            Panel(raised) {
                if (!g.owner) Link({ prompt = RaidPrompt(roster, PromptKind.OWNER, g.id) }) {
                    Column(Modifier.weight(1f)) {
                        Text("Make owner")
                        Text(roster.owner?.let { "${plain(roster.member(it)?.name.orEmpty())} stops being Raid owner" }
                            ?: "Resume the Raid", color = muted)
                    }
                }
                Link({ onActivityPage(ActivityPage(route.entry, route.instance, route.raid, route.goblin)) }) {
                    Column(Modifier.weight(1f)) {
                        Text("View messages with Members")
                        host.live?.history?.let { h ->
                            Text("${h.messages.count { it.raid == page.id && it.involves(g.id) }} in this Raid", color = muted)
                        }
                    }
                }
                Link({ prompt = RaidPrompt(roster, PromptKind.REMOVE, g.id) }) {
                    Column(Modifier.weight(1f)) {
                        Text("Remove from Raid", color = palette.error)
                        Text("Keeps running, no longer a Member", color = muted)
                    }
                }
            }
        }
    }
}

@Composable
internal fun InviteScreen(
    state: Overview, back: () -> Unit, route: Invite, model: RaidViewModel, onProjects: (Projects) -> Unit,
) {
    val ui by model.uiState.collectAsStateWithLifecycle()
    val page = RaidPage(route.entry, route.instance, route.raid)
    val roster = state.roster(page)
    Page(back, "Invite to " + (roster?.raid?.name?.let(::plain) ?: "Raid")) {
        model.Status(page)
        if (roster == null || roster.raid.paused) return@Page Unavailable()
        val host = state.host(page.id)
        HostChip(host.entry.label)
        Text("Goblins you add join as Invited members.", color = muted)
        var query by remember { mutableStateOf("") }
        val choices = remember { mutableStateMapOf<Goblin, String>() }
        var original by remember { mutableStateOf(roster) }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Search Goblins") })
        val candidates = host.goblins.values.filter { it.raid?.id != page.id &&
            it.agentName.contains(query.trim(), ignoreCase = true) }
        if (candidates.isEmpty()) Text("No matching Goblins", color = muted)
        for ((project, group) in candidates.groupBy { it.project }) {
            Text(plain(project?.projectName ?: "Project unavailable"), color = muted,
                style = MaterialTheme.typography.labelLarge)
            Panel {
                Column(Modifier.padding(horizontal = 14.dp)) {
                    for (g in group) {
                        val selected = choices.keys.firstOrNull { it.id == g.id }
                        if (g.raid != null) Column(Modifier.padding(start = 36.dp, top = 10.dp, bottom = 10.dp)) {
                            Candidate(g)
                            Text("In Raid ${plain(checkNotNull(g.raid).name)}", color = muted)
                        } else Choice(selected != null, choices.size < 16 || selected != null,
                            choose = {
                                if (choices.isEmpty()) original = roster
                                if (selected != null) choices.remove(selected) else choices[g] = ""
                            }) {
                            Candidate(g)
                        }
                    }
                }
            }
        }
        Panel {
            Link({ onProjects(Projects(route.entry, route.instance, route.raid)) }) {
                Column(Modifier.weight(1f)) {
                    Text("Start a new Goblin in this Raid", color = lime)
                    Text("Choose a Configuration and project", color = muted)
                }
            }
        }
        if (choices.isNotEmpty()) RoleHelp()
        choices.keys.sortedBy { host.goblins.keys.indexOf(it.id) }.forEach { g ->
            key(g.id) {
                Text("Role for ${plain(g.agentName)} (optional)", fontWeight = FontWeight.Bold)
                RolePicker(roster, choices.getValue(g)) { choices[g] = it }
            }
        }
        if (choices.isNotEmpty()) {
            val stale = original != roster || choices.keys.any { !it.canStillInvite(host.goblins[it.id]) }
            if (stale) {
                Text("The Raid or a selected Goblin changed. Review your selection.", color = amber)
                TextButton({ choices.clear() }) { Text("Clear selection") }
            }
            val title = if (choices.size == 1) "Invite ${plain(choices.keys.single().agentName)}" +
                choices.values.single().let { if (it.isBlank()) "" else " as ${plain(it)}" }
                else "Invite ${choices.size} Goblins"
            Button({
                model.apply(original, RaidAction.Add(choices.toMap().mapValues { it.value.ifEmpty { null } }))
                choices.clear()
            }, Modifier.fillMaxWidth(), enabled = !stale && ui.busy[page] != true &&
                choices.values.all { it.isEmpty() || rolePattern.matches(it) }) { Text(title) }
        }
    }
}

@Composable
private fun RoleHelp() {
    Text("A Role describes the work. It doesn’t change what a Goblin can do.", color = muted)
}

@Composable
private fun Candidate(g: Goblin) {
    Text(plain(g.agentName), color = if (g.raid == null) palette.onSurface else muted,
        style = LocalTextStyle.current.copy(lineBreak = LineBreak.Paragraph, hyphens = Hyphens.Auto))
    val activity = when (g.activity) {
        Activity.WORKING -> " · working"
        Activity.IDLE -> " · idle"
        Activity.WAITING -> " · waiting for you"
        Activity.UNKNOWN -> " · Status unknown"
        null -> ""
    }
    Text(plain(g.configuration) + activity, color = muted, style = MaterialTheme.typography.bodyMedium)
}
