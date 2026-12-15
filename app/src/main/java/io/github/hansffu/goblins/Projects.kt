package io.github.hansffu.goblins

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.launch

private val Context.projectStore by preferencesDataStore("projects")

internal class ProjectsModel(context: Context, private val manager: ConnectionManager) : ViewModel() {
    private val store = context.applicationContext.projectStore
    val pins = store.data
    val history = mutableStateMapOf<Pair<String, String>, List<RecentProject>>()

    fun refresh(entry: String, instance: String) {
        viewModelScope.launch { history[entry to instance] = manager.recentProjects(entry, instance) }
    }

    fun pin(project: ItemId, add: Boolean) {
        viewModelScope.launch {
            store.edit {
                val key = stringSetPreferencesKey(project.entry)
                val old = it[key].orEmpty()
                it[key] = if (add) old + project.remote else old - project.remote
            }
        }
    }
}

@Composable
internal fun ShellUi.ProjectScreen(route: Projects, model: ProjectsModel) = Page("Start work") {
    val hosts = state.connected.filter { route.entry == null ||
        it.entry.id == route.entry && it.live?.instance == route.instance }
    if (route.entry != null) {
        val raid = state.raid(route.entry, route.instance.orEmpty(), route.raid.orEmpty())
            ?.takeUnless { it.paused } ?: return@Page Unavailable()
        RaidChip(raid.name)
    }
    var query by rememberSaveable { mutableStateOf("") }
    val preferences by model.pins.collectAsState(null)
    val pinned = hosts.flatMap { host ->
        preferences?.get(stringSetPreferencesKey(host.entry.id)).orEmpty().map { ItemId(host.entry.id, it) }
    }
    val history = hosts.flatMap { host ->
        val instance = checkNotNull(host.live).instance
        LaunchedEffect(host.entry.id, instance) { model.refresh(host.entry.id, instance) }
        model.history[host.entry.id to instance].orEmpty()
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
                Link({ open(Setup(id.entry, state.instance(id), id.remote, route.raid)) }) {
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
