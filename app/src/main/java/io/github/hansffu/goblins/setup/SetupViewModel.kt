package io.github.hansffu.goblins.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.conversation.ConversationViewModel
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal data class SetupState(
    val message: String = "",
    val selected: Configuration? = null,
    val raidChoice: RaidChoice = RaidChoice(),
    val role: String? = null,
    val busy: Boolean = false,
    val result: RunResult? = null,
    val submitted: RunWork? = null,
    val hostLabel: String = "",
)

internal class SetupViewModel(private val manager: ConnectionManager) : ViewModel() {
    private val form = MutableStateFlow(SetupState())
    val uiState = form.asStateFlow()
    val unconfirmed = manager.unconfirmed

    suspend fun configurations(route: Setup) = manager.configurations(route.entry, route.instance)

    fun message(text: String) = form.update { it.copy(message = text) }
    fun select(config: Configuration?) = form.update { it.copy(selected = config, result = null) }
    fun role(value: String?) = form.update { it.copy(role = value) }
    fun chooseRaid(choice: RaidChoice) = form.update {
        val same = choice.existing?.id == it.raidChoice.existing?.id && choice.newName == it.raidChoice.newName
        it.copy(role = it.role.takeIf { same }, raidChoice = choice, result = null)
    }

    fun retryMessage(chat: ConversationViewModel, draft: Draft, work: RunWork, id: ItemId, result: RunResult.Incomplete) {
        chat.submit(draft, null, guard = {
            work.canMessage(manager.connections.value[id.entry] as? Connection.Live, id)
        }, unconfirmed = {
            form.update { it.copy(result = result.copy(reason = "Message delivery is unconfirmed. It won’t be sent again.",
                uncertain = true, canRetryMessage = false)) }
        }) { thread -> form.update { it.copy(result = RunResult.Done(id.remote, thread)) } }
    }

    fun submit(work: RunWork, label: String) {
        val current = form.value
        if (current.busy || current.result?.let { it !is RunResult.Refused } == true) return
        form.value = current.copy(submitted = work, hostLabel = label, busy = true, result = null)
        viewModelScope.launch {
            try {
                val result = manager.startWork(work)
                form.update { it.copy(result = result) }
            } finally {
                form.update { it.copy(busy = false) }
            }
        }
    }
}
