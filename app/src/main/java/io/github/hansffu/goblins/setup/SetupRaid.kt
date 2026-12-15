@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.hansffu.goblins.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.raids.PausedNotice
import io.github.hansffu.goblins.raids.RolePicker
import io.github.hansffu.goblins.ui.components.Link
import io.github.hansffu.goblins.ui.components.Panel
import io.github.hansffu.goblins.ui.components.plain
import io.github.hansffu.goblins.ui.theme.*

internal data class RaidChoice(val existing: Raid? = null, val newName: String? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SetupRaid(
    ui: SetupState, onRaid: (RaidChoice) -> Unit, onRole: (String?) -> Unit, fixed: Boolean, roster: Roster?,
    rosters: List<Roster>, project: String,
) {
    var choosingRaid by remember { mutableStateOf(false) }
    var choosingRole by remember { mutableStateOf(false) }
    val choice = ui.raidChoice
    val name = roster?.raid?.name ?: choice.existing?.name ?: choice.newName
    if (fixed) {
        if (name != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Joins", Modifier.alignByBaseline())
            Text(plain(name), Modifier.alignByBaseline().background(greenTint, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 5.dp), color = lime)
            ui.selected?.let { Text("· ${it.name}", Modifier.alignByBaseline()) }
        }
    } else {
        val value = when {
            choice.newName != null -> "New Raid · ${choice.newName}"
            name != null -> "Raid · ${plain(name)}"
            else -> "Raid · None"
        }
        ChoiceRow(value, "Change Raid", name != null) { if (!ui.busy) choosingRaid = true }
    }
    if (name != null) ChoiceRow("Role · ${ui.role ?: "No role"}", "Change Role", false) {
        if (!ui.busy) choosingRole = true
    }
    if (choosingRaid) {
        RaidSheet(choice, rosters, project, { choosingRaid = false }) {
            onRaid(it)
            choosingRaid = false
        }
    }
    if (choosingRole) {
        var role by remember { mutableStateOf(ui.role.orEmpty()) }
        ChoiceSheet("Role", role.isEmpty() || rolePattern.matches(role), { choosingRole = false }, {
            onRole(role.ifEmpty { null })
            choosingRole = false
        }) {
            RolePicker(roster, role, optional = true) { role = it }
        }
    }
}

@Composable
private fun ChoiceRow(value: String, action: String, highlight: Boolean, change: () -> Unit) {
    Panel {
        Link(change, actionLabel = action) {
            Text(value, Modifier.weight(1f), color = if (highlight) lime else muted)
            Text("Change", color = lime)
        }
    }
}

@Composable
private fun ChoiceSheet(title: String, valid: Boolean, close: () -> Unit, use: () -> Unit,
    body: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.imePadding().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp), content = body)
            Button(use, Modifier.fillMaxWidth(), enabled = valid) { Text("Use $title") }
        }
    }
}

@Composable
private fun RaidSheet(current: RaidChoice, rosters: List<Roster>, project: String,
    close: () -> Unit, choose: (RaidChoice) -> Unit) {
    var selected by remember { mutableStateOf(current.existing) }
    var creating by remember { mutableStateOf(current.newName != null) }
    var name by remember {
        mutableStateOf(current.newName ?: project.lowercase().replace(Regex("[^a-z0-9-]+"), "-")
            .dropWhile { it !in 'a'..'z' }.take(32).ifEmpty { "team" })
    }
    val error = when {
        name.isBlank() -> "Enter a Raid name."
        !rolePattern.matches(name) -> "Start with a–z. Use a–z, 0–9 or hyphens, up to 32 characters."
        rosters.any { it.raid.name == name } -> "Raid name already in use."
        else -> null
    }
    val active = rosters.singleOrNull { it.raid.id == selected?.id }?.raid
    val valid = if (creating) error == null else selected == null || active?.paused == false
    ChoiceSheet("Raid", valid, close, { choose(if (creating) RaidChoice(newName = name) else RaidChoice(active)) }) {
        @Composable fun option(checked: Boolean, select: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
            Row(Modifier.fillMaxWidth().background(if (checked) greenTint else raised)
                .selectable(checked, role = Role.RadioButton, onClick = select)
                .heightIn(min = 56.dp).padding(horizontal = 13.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), content = content)
                RadioButton(checked, onClick = null)
            }
        }
        option(!creating && selected == null, { creating = false; selected = null }) { Text("No Raid") }
        if (selected != null && active == null && !creating) Text("${plain(selected!!.name)} · No longer available", color = amber)
        for (item in rosters) {
            val raid = item.raid
            val count = item.members.size
            val checked = !creating && selected?.id == raid.id
            if (raid.paused) {
                Column(Modifier.fillMaxWidth().background(raised).padding(13.dp)) {
                    Text(plain(raid.name), color = lime)
                    PausedNotice("Paused · Pick a new owner first.")
                }
            } else option(checked, { selected = raid; creating = false }) {
                Text(plain(raid.name), color = lime, fontWeight = FontWeight.Bold)
                Text("● Active · $count " + if (count == 1) "member" else "members", color = muted)
            }
        }
        option(creating, { creating = true; selected = null }) { Text("New Raid…") }
        if (creating) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Raid name") }, isError = error != null,
            supportingText = { Text(error ?: "The new Goblin will own this Raid.") })
    }
}
