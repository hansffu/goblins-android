package io.github.hansffu.goblins.setup

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.instance
import io.github.hansffu.goblins.raids.raid
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.lime
import io.github.hansffu.goblins.ui.theme.muted

@Composable
internal fun ProjectScreen(
    state: Overview, back: () -> Unit, route: Projects, model: ProjectsViewModel, onSetup: (Setup) -> Unit,
) = Page(back, "Start work") {
    val hosts = state.connected.filter { route.entry == null ||
        it.entry.id == route.entry && it.live?.instance == route.instance }
    if (route.entry != null) {
        val raid = state.raid(route.entry, route.instance.orEmpty(), route.raid.orEmpty())
            ?.takeUnless { it.paused } ?: return@Page Unavailable()
        RaidChip(raid.name)
    }
    var query by rememberSaveable { mutableStateOf("") }
    val preferences by model.pins.collectAsStateWithLifecycle()
    val recentProjects by model.history.collectAsStateWithLifecycle()
    val pinned = hosts.flatMap { host ->
        preferences?.get(stringSetPreferencesKey(host.entry.id)).orEmpty().map { ItemId(host.entry.id, it) }
    }
    val history = hosts.flatMap { host ->
        val instance = checkNotNull(host.live).instance
        LaunchedEffect(host.entry.id, instance) { model.refresh(host.entry.id, instance) }
        recentProjects[host.entry.id to instance].orEmpty()
    }
    val recent = history.sortedByDescending { it.updated }.map { it.project } + hosts.flatMap {
        (it.live!!.goblins + it.live!!.inactive).mapNotNull { g -> g.project }
    }
    Text("Step 1 of 2 · Choose a project", color = muted)
    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Search projects and paths") })
    if (route.entry == null && hosts.size < state.hosts.size)
        Text("Some Hosts aren’t connected. Their projects aren’t shown.", color = muted)
    val matches = (pinned + recent).distinct().filter { it.remote.startsWith("/") &&
        safeLine(it.remote) == it.remote && it.remote.contains(query.trim(), ignoreCase = true) }
    for ((title, rows) in listOf("PINNED" to matches.filter { it in pinned }, "RECENT" to matches.filterNot { it in pinned })) {
        if (rows.isEmpty()) continue
        Label(title, muted, 12, true)
        Panel {
            for (id in rows) {
                val selected = id in pinned
                Link({ onSetup(Setup(id.entry, state.instance(id), id.remote, route.raid)) }) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(id.projectName, fontWeight = FontWeight.Bold)
                        HostChip(state.host(id).entry.label)
                        Text(id.remote, color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton({ model.pin(id, !selected) }) {
                        val action = if (selected) "Unpin" else "Pin"
                        Icon(Icons.Default.Star, "$action ${id.projectName}", tint = if (selected) lime else muted)
                    }
                }
            }
        }
    }
    if (matches.isEmpty()) Text(if (query.isBlank()) "No recent projects on connected Hosts." else "No matching projects.")
}
