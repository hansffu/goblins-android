package io.github.hansffu.goblins.setup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.conversation.*
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.navigation.Root
import io.github.hansffu.goblins.navigation.RunDestination
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.raids.RaidPage
import io.github.hansffu.goblins.raids.roster
import io.github.hansffu.goblins.ui.components.*
import io.github.hansffu.goblins.ui.theme.*

private val Configuration.summary get() = (listOf(name) + options.map { "${it.key}=${it.value}" }).joinToString(" · ")

@Composable
internal fun SetupScreen(
    state: Overview, back: () -> Unit, route: Setup, model: SetupViewModel, chat: ConversationViewModel,
    onRaidPage: (RaidPage) -> Unit, finish: (RunDestination) -> Unit,
) {
    val ui by model.uiState.collectAsStateWithLifecycle()
    val host = state.host(route.entry, route.instance)
    val live = host?.live
    val project = ItemId(route.entry, route.project)
    val result = ui.result
    if (result is RunResult.Done) {
        val profile = Profile(route.entry, route.instance, result.session)
        val listed = result.conversation == null || live?.conversations?.any {
            it.id.remote == result.conversation && it.goblin == ItemId(route.entry, result.session)
        } == true
        if (listed) LaunchedEffect(result) { finish(profile.afterRun(result.conversation)) }
        else Page(back, "First message sent") {
            Text("Waiting for the Server to list the conversation…")
            Action("Open Goblin") { finish(profile) }
        }
        return
    }
    if (result is RunResult.Incomplete) {
        val chatState by chat.uiState.collectAsStateWithLifecycle()
        IncompleteRun(back, route, live, ui, result, chatState, chat::edit, finish) { draft, work, id ->
            model.retryMessage(chat, draft, work, id, result)
        }
        return
    }
    var refresh by remember { mutableIntStateOf(0) }
    var catalog by remember(live?.connectionId, refresh) { mutableStateOf<Configurations?>(null) }
    LaunchedEffect(live?.connectionId, refresh) {
        if (live != null) catalog = model.configurations(route)
    }
    val seen = live?.let {
        (it.goblins + it.inactive).asReversed().sortedByDescending { g -> g.project == project }
            .mapNotNull { g -> g.launch?.takeIf(Configuration::valid) }.distinct()
    }.orEmpty()
    val available = catalog as? Configurations.Available
    val choices = if (catalog == Configurations.Unsupported) seen.map { it.copy(seen = true) }
        else available?.choices.orEmpty()
    LaunchedEffect(choices) {
        if (ui.selected == null) {
            val preferred = seen.firstNotNullOfOrNull { past -> choices.find { it.name == past.name } }
            model.select(preferred ?: choices.firstOrNull())
        }
    }
    val config = ui.selected
    val choice = ui.raidChoice
    val raidId = route.raid?.let { ItemId(route.entry, it) } ?: choice.existing?.id
    val roster = raidId?.let { live?.roster(it) }
    val raid = roster?.raid
    val rosters = live?.rosters.orEmpty()
    val pending by model.unconfirmed.collectAsStateWithLifecycle()
    val work = config?.let { RunWork(project, route.instance, it, ui.message, raid, choice.newName, ui.role) }
    val reason = when {
        live == null -> "Host disconnected or restarted. Check Hosts."
        raidId != null && raid == null -> "This Raid is no longer available."
        choice.newName != null && rosters.any { it.raid.name == choice.newName } -> "Raid name already in use. Choose another."
        raid?.paused == true -> "This Raid is paused. Pick a new owner first."
        !project.remote.startsWith("/") || safeLine(project.remote) != project.remote -> "Project path unavailable."
        ui.message.toByteArray().size > 8192 -> "Shorten your message to 8 KiB or less."
        catalog == null -> "Checking Configurations…"
        config?.matches(catalog) == false ->
            "Configuration changed or unavailable. Choose again."
        work == null && catalog == Configurations.Unavailable -> "Configurations unavailable. Open Change to retry or enter one."
        work == null && available != null && choices.isEmpty() -> "No Configurations in this manifest. Open Change to enter one."
        work == null -> "Choose a Configuration."
        pending.values.any(work::matches) -> "Waiting to confirm the last Run."
        else -> null
    }
    SetupForm(back, route, host, project, ui, choices, roster, rosters, work, reason, catalog, { refresh++ },
        onMessage = model::message, onSelect = model::select, onRaid = model::chooseRaid,
        onRole = model::role, onRaidPage = onRaidPage, submit = model::submit)
}

@Composable
private fun IncompleteRun(
    back: () -> Unit,
    route: Setup, live: Connection.Live?, ui: SetupState, result: RunResult.Incomplete,
    chatState: ConversationState, edit: (Draft) -> Unit, finish: (RunDestination) -> Unit,
    retry: (Draft, RunWork, ItemId) -> Unit,
) {
    val submitted = checkNotNull(ui.submitted)
    val work = result.confirmedRaid?.let { submitted.copy(raid = it, newRaid = null) }
        ?: submitted
    val session = result.session
    val target = session?.let { Profile(route.entry, route.instance, it) }
    val key = target?.thread("")
    val sending = key != null && key in chatState.sending
    BackHandler(enabled = sending) {}
    Page(if (sending) ({}) else back, if (result.uncertain) "Unconfirmed" else "Partly done") {
        result.name?.let { Heading(plain(it)) }
        val context = "${work.config.name} in ${work.project.projectName} on ${ui.hostLabel}"
        Text(plain(if (session == null) "Tried to start $context." else context))
        Text(safeLine(result.reason), color = amber)
        if (work.message.isNotBlank()) {
            Text("Your message", color = muted, style = MaterialTheme.typography.bodySmall)
            Panel(greenTint) {
                androidx.compose.foundation.text.selection.SelectionContainer(Modifier.padding(12.dp)) {
                    Text(work.message)
                }
            }
            if (result.canRetryMessage && key != null && session != null) {
                val id = ItemId(route.entry, session)
                val draft = chatState.draft(key)
                LaunchedEffect(key, chatState.ready) {
                    if (chatState.ready && draft.body.isEmpty() && draft.subject == null && key !in chatState.sending)
                        edit(draft.copy(body = work.message))
                }
                if (work.canMessage(live, id)) {
                    Button({
                        retry(draft, work, id)
                    }, Modifier.fillMaxWidth(), enabled = !sending && chatState.ready && draft.body == work.message) {
                        Text(if (sending) "Sending…" else "Send message")
                    }
                }
            }
        }
        work.raid?.let { raid ->
            if (!result.canRetryMessage && live?.roster(raid.id) != null) {
                OutlinedButton({ finish(RaidPage(route.entry, route.instance, raid.id.remote)) },
                    Modifier.fillMaxWidth()) { Text("Open ${plain(raid.name)}") }
            }
        }
        if (target != null) {
            OutlinedButton({ finish(target) }, Modifier.fillMaxWidth(), enabled = !sending) {
                Text("Open ${plain(result.name ?: "Goblin")}")
            }
        } else Action("Go to Home") { finish(Root) }
    }
}

@Composable
private fun SetupForm(
    back: () -> Unit,
    route: Setup, host: HostOverview?, project: ItemId, ui: SetupState, choices: List<Configuration>,
    roster: Roster?, rosters: List<Roster>, work: RunWork?, reason: String?,
    catalog: Configurations?, refresh: () -> Unit,
    onMessage: (String) -> Unit, onSelect: (Configuration) -> Unit, onRaid: (RaidChoice) -> Unit,
    onRole: (String?) -> Unit, onRaidPage: (RaidPage) -> Unit, submit: (RunWork, String) -> Unit,
) {
    val result = ui.result
    val raid = roster?.raid
    val config = ui.selected
    var editing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    BackHandler(enabled = ui.busy) {}
    Page(if (ui.busy) ({}) else back, "Start work", footer = {
        Column {
            if (!ui.busy) {
                if (reason != null) Text(reason, color = amber)
                if (raid?.paused == true) {
                    TextButton({ onRaidPage(RaidPage(route.entry, route.instance, raid.id.remote)) }) {
                        Text("Open ${plain(raid.name)}")
                    }
                }
                if (result is RunResult.Refused) Text(result.reason, color = palette.error)
            }
            Button({
                focus.clearFocus()
                if (work != null && reason == null) submit(work, checkNotNull(host).entry.label)
            }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = reason == null && !ui.busy) {
                if (ui.busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (ui.busy) "Running…" else "Run")
            }
        }
    }) {
        Text("Step 2 of 2 · ${project.projectName}", fontWeight = FontWeight.Bold)
        host?.let { HostChip(it.entry.label) }
        Text("Works in ${safeLine(project.remote)} and can change files there.", color = muted)
        OutlinedTextField(ui.message, onMessage, Modifier.fillMaxWidth(),
            enabled = !ui.busy, minLines = 3, maxLines = 7, label = { Text("First message (optional)") },
            placeholder = { Text("What should it do?") })
        Panel {
            Link({ if (!ui.busy) { refresh(); editing = true } }) {
                Column(Modifier.weight(1f)) {
                    Text("Configuration", fontWeight = FontWeight.Bold)
                    Text(config?.summary ?: "Choose a Configuration", color = muted)
                }
                Text("Change", color = lime)
            }
        }
        SetupRaid(ui, onRaid, onRole, route.raid != null, roster, rosters, project.projectName)
    }
    if (editing) ConfigurationSheet(catalog, choices, config, { editing = false }) {
        onSelect(it)
        editing = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigurationSheet(catalog: Configurations?, choices: List<Configuration>, current: Configuration?,
    close: () -> Unit, choose: (Configuration) -> Unit) {
    var selected by remember { mutableStateOf(current?.takeIf { it.target != null || it.seen }) }
    var name by remember { mutableStateOf(current?.name.orEmpty()) }
    var manifest by remember { mutableStateOf(current?.manifest.orEmpty()) }
    var expanded by remember { mutableStateOf(false) }
    val options = remember { current?.options.orEmpty().toList().toMutableStateList() }
    val target = selected?.target
    val value = Configuration(name, manifest, options.toMap(), target, selected?.seen == true)
    val stale = !value.matches(catalog)
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.imePadding().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Configuration", style = MaterialTheme.typography.titleLarge)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (catalog) {
                    null -> Text("Checking Configurations…", color = muted)
                    Configurations.Unsupported -> {
                        Text("This Server doesn’t support discovery.", color = muted)
                        if (choices.isNotEmpty()) Text("Seen on this Host", color = muted)
                    }
                    Configurations.Unavailable -> Text("Configurations unavailable. Reopen to retry.", color = amber)
                    is Configurations.Available -> {
                        if (choices.isEmpty()) Text("No Configurations in this manifest.")
                        Text(safeLine(catalog.manifest), color = muted)
                    }
                }
                for (item in choices + listOf(null)) {
                    val active = !stale && if (target == null) item == selected else item?.target == target
                    Link({
                        if (active) return@Link
                        selected = item
                        name = item?.name.orEmpty()
                        manifest = item?.manifest.orEmpty()
                        options.clear()
                        options.addAll(item?.options.orEmpty().toList())
                    }, if (active) greenTint else raised) {
                        Column(Modifier.weight(1f)) {
                            Text(item?.summary ?: "Other Configuration…", fontWeight = FontWeight.Bold)
                            item?.let {
                                val detail = it.target?.description ?: it.manifest
                                if (detail.isNotBlank()) Text(safeLine(detail), color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (active) Text("✓", color = lime)
                    }
                }
                if (selected == null) {
                    OutlinedTextField(name, { name = it; options.clear() }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Configuration name") })
                    OutlinedTextField(manifest, { manifest = it; options.clear() }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Absolute manifest path") })
                }
                if (target != null && !stale) {
                    for ((key, option) in target.options) {
                        Text(safeLine(key), fontWeight = FontWeight.Bold)
                        option.description?.let { Text(safeLine(it), color = muted) }
                        val chosen = value.options[key]
                        for (choice in listOf(null) + option.choices.keys) {
                            val active = choice == chosen
                            Link({
                                options.removeAll { it.first == key }
                                if (choice != null) options.add(key to choice)
                            }, if (active) greenTint else raised) {
                                Column(Modifier.weight(1f)) {
                                    Text(choice?.let(::safeLine) ?: "No override")
                                    option.choices[choice]?.description?.let { Text(safeLine(it), color = muted) }
                                }
                                if (active) Text("✓", color = lime)
                            }
                        }
                    }
                }
                if (target == null) TextButton({ expanded = !expanded }) { Text("Launch options (${options.size}) " + if (expanded) "−" else "+") }
                if (target == null && expanded) {
                    Text("Options sent to the Configuration when it starts.", color = muted)
                    options.forEachIndexed { index, (k, v) ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(k, { options[index] = it to v }, Modifier.weight(1f),
                                singleLine = true, label = { Text("Key") })
                            IconButton({ options.removeAt(index) }) {
                                Icon(Icons.Default.Close, "Remove ${k.ifBlank { "option" }}")
                            }
                        }
                        OutlinedTextField(v, { options[index] = k to it }, Modifier.fillMaxWidth(),
                            singleLine = true, label = { Text("Value") })
                    }
                    if (options.size < 16) TextButton({ options.add("" to "") }) { Text("+ Add option") }
                }
            }
            val valid = value.valid && options.size == value.options.size && safeLine(manifest) == manifest
            if (stale && catalog != null) Text("Configuration changed. Choose again.", color = amber)
            else if (!valid) Text("Enter a name, absolute path and unique option keys with values.", color = amber)
            Button({ choose(value) }, Modifier.fillMaxWidth(), enabled = valid && !stale && catalog != null) { Text("Use Configuration") }
        }
    }
}
