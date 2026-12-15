package io.github.hansffu.goblins

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.domain.*

@Composable
internal fun ShellUi.SearchScreen() = Page("Search") {
    var query by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), label = { Text("Goblins, projects and subjects") })
    if (query.isBlank()) {
        Text("Enter a Goblin name, project name or conversation subject.", color = muted)
        return@Page
    }
    val matches = state.search(query)
    if (matches.goblins.isNotEmpty()) {
        Label("GOBLINS", muted, 12, true)
        Panel {
            for (g in matches.goblins) Link({ open(state.profile(g.id)) }) {
                Column(Modifier.weight(1f)) {
                    Label(g.agentName, bold = true)
                    ContextLine(g, state.host(g.id).entry.label)
                }
            }
        }
    }
    if (matches.projects.isNotEmpty()) ProjectList(matches.projects)
    if (matches.threads.isNotEmpty()) {
        Label("CONVERSATIONS", muted, 12, true)
        Panel { matches.threads.forEach { ConversationLink(it) } }
    }
    if (matches.goblins.isEmpty() && matches.projects.isEmpty() && matches.threads.isEmpty())
        Text(if (state.refreshing) "Updating conversations…" else "No matches on connected Hosts")
}

@Composable
internal fun ShellUi.ConversationLink(thread: Conversation) {
    val host = state.host(thread.id)
    val g = host.identity(thread.goblin) ?: return
    Link({ open(state.profile(thread.goblin).thread(thread.id.remote)) }) {
        Column(Modifier.weight(1f)) {
            Label(thread.subject.ifBlank { "Conversation" }, bold = true)
            Label(g.agentName, muted, 13)
            ContextLine(g, host.entry.label)
        }
    }
}

@Composable
private fun ShellUi.ProjectList(items: List<ItemId>, raid: String? = null) {
    Label("PROJECTS", muted, 12, true)
    Panel {
        for (id in items) Link({ open(Setup(id.entry, state.instance(id), id.remote, raid)) }) {
            Column(Modifier.weight(1f)) {
                Label(id.projectName, bold = true)
                Label("${state.host(id).entry.label} · ${id.remote}", muted, 12)
            }
        }
    }
}

@Composable
internal fun ShellUi.ProjectScreen(route: Projects) = Page("Start work") {
    val projects = state.projects.filter { route.entry == null || it.entry == route.entry }
    if (route.entry != null) {
        val raid = state.raid(route.entry, route.instance ?: "", route.raid ?: "")?.takeUnless { it.paused } ?: return@Page Unavailable()
        RaidChip(raid.name)
    }
    Heading("Choose a project")
    if (projects.isEmpty()) Text("No projects available on connected Hosts.")
    else ProjectList(projects, route.raid)
}

@Composable
internal fun ShellUi.SetupScreen(route: Setup) = Page("Start work") {
    val host = state.host(route.entry, route.instance) ?: return@Page Unavailable()
    val project = ItemId(route.entry, route.project)
    if (project !in state.projects) return@Page Unavailable()
    Label(project.projectName, size = 25, bold = true)
    HostChip(host.entry.label)
    Label(project.remote, muted)
    route.raid?.let {
        val raid = state.raid(route.entry, route.instance, it)?.takeUnless { it.paused } ?: return@Page Unavailable()
        RaidChip(raid.name)
    }
    Label("Configuration", bold = true)
    Text("Configuration selection and Run are unavailable in this build.", color = muted)
}
