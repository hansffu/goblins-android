package io.github.hansffu.goblins.raids

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.ui.components.plain
import io.github.hansffu.goblins.ui.theme.amber
import io.github.hansffu.goblins.ui.theme.lime
import io.github.hansffu.goblins.ui.theme.palette

internal enum class PromptKind { REMOVE, OWNER, PICK, DISSOLVE, STOP }
internal data class RaidPrompt(val roster: Roster, val kind: PromptKind, val id: ItemId? = null)

@Composable
internal fun Danger(title: String, action: () -> Unit) {
    OutlinedButton(action, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(title, color = palette.error) }
}

@Composable
internal fun Choice(selected: Boolean, enabled: Boolean = true, radio: Boolean = false,
    choose: () -> Unit, label: @Composable ColumnScope.() -> Unit) {
    val target = if (radio) Modifier.selectable(selected, enabled, Role.RadioButton, choose)
        else Modifier.toggleable(selected, enabled, Role.Checkbox) { choose() }
    Row(target.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (radio) RadioButton(selected, null, enabled = enabled) else Checkbox(selected, null, enabled = enabled)
        Column(Modifier.weight(1f), content = label)
    }
}

@Composable
internal fun RaidDialog(prompt: RaidPrompt, current: Roster?, model: RaidViewModel, dismiss: () -> Unit) {
    val ui by model.uiState.collectAsStateWithLifecycle()
    RaidConfirmation(prompt, current, ui, model::apply, dismiss)
}

@Composable
private fun RaidConfirmation(
    prompt: RaidPrompt, current: Roster?, ui: RaidState,
    apply: (Roster, RaidAction) -> Unit, dismiss: () -> Unit,
) {
    var old by remember(prompt) { mutableStateOf(prompt.roster) }
    var stop by remember(prompt) { mutableStateOf(false) }
    var selected by remember(prompt) { mutableStateOf(emptySet<ItemId>()) }
    var member by remember(prompt) { mutableStateOf(prompt.id) }
    val stale = old != current
    val canReview = current != null && current.page == old.page && when (prompt.kind) {
        PromptKind.OWNER -> prompt.id != current.owner && prompt.id?.let(current::member)?.running == true
        PromptKind.REMOVE -> prompt.id?.let(current::member)?.running == true
        PromptKind.PICK, PromptKind.STOP -> current.raid.paused
        PromptKind.DISSOLVE -> true
    }
    val closed = stale && !canReview
    val left = old.members.firstOrNull { current != null && current.member(it.id) == null }
    fun label(row: RaidMember): String {
        val collision = (prompt.roster.members + current?.members.orEmpty()).any {
            it.name == row.name && it.id != row.id
        }
        val suffix = if (collision) " · …" + plain(row.id.remote.takeLast(6)) else ""
        val added = if (collision && prompt.roster.member(row.id) == null) " (new Member)" else ""
        return plain(row.name) + suffix + added
    }
    fun name(id: ItemId?) = id?.let(old::member)?.name?.let(::plain).orEmpty()
    val title = when (prompt.kind) {
        PromptKind.REMOVE -> if (closed) "Can’t remove ${name(member)}" else "Remove ${name(member)} from ${plain(old.raid.name)}?"
        PromptKind.OWNER -> "Make ${name(member)} Raid owner?"
        PromptKind.PICK -> "Pick a new owner"
        PromptKind.DISSOLVE -> "Dissolve ${plain(old.raid.name)}?"
        PromptKind.STOP -> "Stop Members"
    }
    val confirm = when (prompt.kind) {
        PromptKind.REMOVE -> "Remove"
        PromptKind.OWNER, PromptKind.PICK -> "Make owner"
        PromptKind.DISSOLVE -> if (stop) "Dissolve and stop ${old.members.size}" else "Dissolve"
        PromptKind.STOP -> if (selected.isEmpty()) "Stop Members" else "Stop ${selected.size} Member" + if (selected.size == 1) "" else "s"
    }
    val action = when (prompt.kind) {
        PromptKind.REMOVE -> member?.let { RaidAction.Remove(it) }
        PromptKind.OWNER, PromptKind.PICK -> member?.let { RaidAction.Owner(it) }
        PromptKind.DISSOLVE -> RaidAction.Dissolve(stop)
        PromptKind.STOP -> RaidAction.Stop(selected).takeIf { selected.isNotEmpty() }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        val scroll = rememberScrollState()
        LaunchedEffect(stale) { scroll.scrollTo(0) }
        Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (stale) Text(when {
                current == null -> "The Raid is no longer available."
                left != null -> "${label(left)} already left the Raid."
                current.owner != old.owner -> "The Raid owner changed."
                else -> "The Raid membership or Roles changed."
            } + " Nothing was sent.", color = amber)
            if (stale && canReview) {
                TextButton({
                    selected = emptySet()
                    stop = false
                    member = prompt.id
                    old = current
                }) { Text("Review changes") }
            }
            if (!closed && (!stale || prompt.kind == PromptKind.DISSOLVE)) {
                RaidChoices(prompt, old, current, member, stop, selected, ::label, ::name,
                    onMember = { member = it }, onStop = { stop = it }, onSelection = { selected = it })
            }
        }
    }, confirmButton = {
        if (!closed) TextButton({ action?.let { apply(old, it) }; dismiss() },
            enabled = action != null && !stale && ui.busy[old.page] != true,
            colors = ButtonDefaults.textButtonColors(contentColor =
                if (action is RaidAction.Owner) lime else palette.error)) { Text(confirm) }
    }, dismissButton = { TextButton(dismiss) { Text(if (closed) "Close" else "Cancel") } })
}

@Composable
private fun RaidChoices(
    prompt: RaidPrompt, old: Roster, current: Roster?, member: ItemId?, stop: Boolean,
    selected: Set<ItemId>, label: (RaidMember) -> String, name: (ItemId?) -> String,
    onMember: (ItemId) -> Unit, onStop: (Boolean) -> Unit, onSelection: (Set<ItemId>) -> Unit,
) {
    val running = (current ?: old).members.filter { it.running }
    val stale = old != current
    when (prompt.kind) {
        PromptKind.REMOVE -> Text("The Goblin keeps running and is no longer a Member." + when {
            old.members.size == 1 -> " This dissolves the Raid."
            member == old.owner -> " The Raid will be paused until you pick a new owner."
            else -> ""
        })
        PromptKind.OWNER, PromptKind.PICK -> {
            if (prompt.kind == PromptKind.PICK) running.forEach { row ->
                Choice(member == row.id, !stale, true, { onMember(row.id) }) { Text(label(row)) }
            }
            if (old.owner == null) Text("The Raid resumes and Members can message each other again.")
            else {
                val former = name(old.owner)
                Text("$former stops being Raid owner.")
                if (old.members.any { it.creator == old.owner })
                    Text("Members $former created stay in the Raid, but $former can no longer stop them.")
                Text("${name(member)} can stop only the Members it creates while it’s Raid owner.")
            }
        }
        PromptKind.DISSOLVE -> {
            Text("Members can no longer message each other in this Raid.")
            (current ?: old).members.forEach { Text(label(it)) }
            Choice(!stop, !stale, true, { onStop(false) }) { Text("Leave them running") }
            Choice(stop, !stale, true, { onStop(true) }) { Text("Stop them too") }
        }
        PromptKind.STOP -> {
            Text("Selected Goblins stop running and leave the Raid. Stopping the last Member dissolves it.")
            Choice(selected.size == running.size, !stale, choose = {
                onSelection(if (selected.size == running.size) emptySet() else running.map { it.id }.toSet())
            }) { Text("Select all") }
            running.forEach { row ->
                Choice(row.id in selected, !stale, choose = {
                    onSelection(if (row.id in selected) selected - row.id else selected + row.id)
                }) { Text(label(row)) }
            }
        }
    }
}
