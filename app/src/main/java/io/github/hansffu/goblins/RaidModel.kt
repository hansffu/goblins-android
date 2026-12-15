package io.github.hansffu.goblins

import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.launch

internal class RaidModel(val manager: ConnectionManager) : ViewModel() {
    val feedback = mutableStateMapOf<RaidPage, String>()
    val busy = mutableStateMapOf<RaidPage, Boolean>()

    fun apply(roster: Roster, action: RaidAction) {
        val key = roster.page
        if (busy[key] == true) return
        busy[key] = true
        feedback.remove(key)
        viewModelScope.launch {
            try {
                feedback[key] = manager.changeRaid(roster, action)
            } finally {
                busy.remove(key)
            }
        }
    }
}

internal val Roster.page get() = RaidPage(raid.id.entry, instance, raid.id.remote)
internal val RaidPage.id get() = ItemId(entry, raid)
internal fun Overview.roster(page: RaidPage) = host(page.entry, page.instance)?.live?.roster(page.id)
