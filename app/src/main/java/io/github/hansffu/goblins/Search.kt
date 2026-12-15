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
        Text(if (state.loadingMailbox) "Updating conversations…" else "No matches on connected Hosts")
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
