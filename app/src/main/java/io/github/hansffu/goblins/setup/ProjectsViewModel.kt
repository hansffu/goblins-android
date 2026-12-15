package io.github.hansffu.goblins.setup

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

private val Context.projectStore by preferencesDataStore("projects")

internal class ProjectsViewModel(context: Context, private val manager: ConnectionManager) : ViewModel() {
    private val store = context.applicationContext.projectStore
    val pins = store.data.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)
    private val recent = MutableStateFlow<Map<Pair<String, String>, List<RecentProject>>>(emptyMap())
    val history = recent.asStateFlow()

    fun refresh(entry: String, instance: String) {
        viewModelScope.launch {
            val projects = manager.recentProjects(entry, instance)
            recent.update { it + ((entry to instance) to projects) }
        }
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
