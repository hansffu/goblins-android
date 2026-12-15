package io.github.hansffu.goblins.raids

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal data class RaidState(
    val feedback: Map<RaidPage, String> = emptyMap(),
    val busy: Map<RaidPage, Boolean> = emptyMap(),
)

internal class RaidViewModel(private val manager: ConnectionManager) : ViewModel() {
    private val mutableState = MutableStateFlow(RaidState())
    val uiState = mutableState.asStateFlow()
    val unconfirmed = manager.unconfirmed

    fun dismiss(page: RaidPage) {
        mutableState.update { it.copy(feedback = it.feedback - page) }
    }

    fun apply(roster: Roster, action: RaidAction) {
        val key = roster.page
        if (uiState.value.busy[key] == true) return
        mutableState.update { it.copy(busy = it.busy + (key to true)) }
        mutableState.update { it.copy(feedback = it.feedback - key) }
        viewModelScope.launch {
            try {
                val result = manager.changeRaid(roster, action)
                mutableState.update { it.copy(feedback = it.feedback + (key to result)) }
            } finally {
                mutableState.update { it.copy(busy = it.busy - key) }
            }
        }
    }
}

internal val Roster.page get() = RaidPage(raid.id.entry, instance, raid.id.remote)
internal val RaidPage.id get() = ItemId(entry, raid)
internal fun Overview.roster(page: RaidPage) = host(page.entry, page.instance)?.live?.roster(page.id)
