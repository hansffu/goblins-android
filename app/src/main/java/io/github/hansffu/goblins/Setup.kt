package io.github.hansffu.goblins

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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.launch

internal class SetupModel(val manager: ConnectionManager) : ViewModel() {
    var message by mutableStateOf("")
    var selected by mutableStateOf<Configuration?>(null)
    var raidChoice by mutableStateOf(RaidChoice())
    var role by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var result by mutableStateOf<RunResult?>(null)

    lateinit var submitted: RunWork
        private set
    lateinit var hostLabel: String
        private set

    fun submit(work: RunWork, label: String) {
        if (busy || result?.let { it !is RunResult.Refused } == true) return
        submitted = work
        hostLabel = label
        busy = true
        result = null
        viewModelScope.launch {
            try {
                result = manager.startWork(work)
            } finally {
                busy = false
            }
        }
    }
}

private val Configuration.summary get() = (listOf(name) + options.map { "${it.key}=${it.value}" }).joinToString(" · ")

@Composable
internal fun ShellUi.SetupScreen(route: Setup, model: SetupModel, chat: ConversationModel, finish: (Any) -> Unit) {
    val host = state.host(route.entry, route.instance)
    val live = host?.live
    val project = ItemId(route.entry, route.project)
    val profile = { session: String -> Profile(route.entry, route.instance, session) }
    val result = model.result
    if (result is RunResult.Done) {
        val listed = result.conversation == null || live?.conversations?.any {
            it.id.remote == result.conversation && it.goblin == ItemId(route.entry, result.session)
        } == true
        if (listed) LaunchedEffect(result) { finish(profile(result.session).afterRun(result.conversation)) }
        else Page("First message sent") {
            Text("Waiting for the Server to list the conversation…")
            Action("Open Goblin") { finish(profile(result.session)) }
        }
        return
    }
    if (result is RunResult.Incomplete) {
        val work = result.confirmedRaid?.let { model.submitted.copy(raid = it, newRaid = null) }
            ?: model.submitted
        val session = result.session
        val target = session?.let { profile(it) }
        val key = target?.thread("")
        val sending = key != null && key in chat.sending
        val page = if (sending) ShellUi(state, open, {}) else this
        BackHandler(enabled = sending) {}
        page.Page(if (result.uncertain) "Unconfirmed" else "Partly done") {
            result.name?.let { Heading(plain(it)) }
            val context = "${work.config.name} in ${project.projectName} on ${model.hostLabel}"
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
                    val draft = chat.draft(key)
                    LaunchedEffect(key, chat.ready) {
                        if (chat.ready && draft.body.isEmpty() && draft.subject == null && key !in chat.sending)
                            chat.edit(draft.copy(body = work.message))
                    }
                    if (work.canMessage(live, id)) {
                        Button({
                            chat.submit(draft, null, guard = {
                                work.canMessage(model.manager.connections.value[route.entry] as? Connection.Live, id)
                            }, unconfirmed = {
                                model.result = result.copy(reason = "Message delivery is unconfirmed. It won’t be sent again.", uncertain = true, canRetryMessage = false)
                            }) { model.result = RunResult.Done(session, it) }
                        }, Modifier.fillMaxWidth(), enabled = !sending && chat.ready && draft.body == work.message) {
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
        return
    }
    val choices = live?.let {
        (it.goblins + it.inactive).asReversed().sortedByDescending { g -> g.project == project }
            .mapNotNull { g -> g.launch?.takeIf(Configuration::valid) }.distinct()
    }.orEmpty()
    LaunchedEffect(choices) {
        if (model.selected == null) model.selected = choices.firstOrNull()
    }
    val config = model.selected
    val choice = model.raidChoice
    val raidId = route.raid?.let { ItemId(route.entry, it) } ?: choice.existing?.id
    val roster = raidId?.let { live?.roster(it) }
    val raid = roster?.raid
    val rosters = live?.rosters.orEmpty()
    val pending by model.manager.unconfirmed.collectAsState()
    val work = config?.let { RunWork(project, route.instance, it, model.message, raid, choice.newName, model.role) }
    val reason = when {
        live == null -> "Host disconnected or restarted. Check Hosts."
        raidId != null && raid == null -> "This Raid is no longer available."
        choice.newName != null && rosters.any { it.raid.name == choice.newName } -> "Raid name already in use. Choose another."
        raid?.paused == true -> "This Raid is paused. Pick a new owner first."
        !project.remote.startsWith("/") || safeLine(project.remote) != project.remote -> "Project path unavailable."
        model.message.toByteArray().size > 8192 -> "Shorten your message to 8 KiB or less."
        work == null -> "Choose a Configuration."
        pending.values.any(work::matches) -> "Waiting to confirm the last Run."
        else -> null
    }
    var editing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    BackHandler(enabled = model.busy) {}
    val page = if (model.busy) ShellUi(state, open, {}) else this
    page.Page("Start work", footer = {
        Column {
            if (!model.busy) {
                if (reason != null) Text(reason, color = amber)
                if (raid?.paused == true) {
                    TextButton({ open(RaidPage(route.entry, route.instance, raid.id.remote)) }) {
                        Text("Open ${plain(raid.name)}")
                    }
                }
                if (result is RunResult.Refused) Text(result.reason, color = palette.error)
            }
            Button({
                focus.clearFocus()
                if (work != null && reason == null) model.submit(work, checkNotNull(host).entry.label)
            }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = reason == null && !model.busy) {
                if (model.busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (model.busy) "Running…" else "Run")
            }
        }
    }) {
        Text("Step 2 of 2 · ${project.projectName}", fontWeight = FontWeight.Bold)
        host?.let { HostChip(it.entry.label) }
        Text("Works in ${safeLine(project.remote)} and can change files there.", color = muted)
        OutlinedTextField(model.message, { model.message = it }, Modifier.fillMaxWidth(),
            enabled = !model.busy, minLines = 3, maxLines = 7, label = { Text("First message (optional)") },
            placeholder = { Text("What should it do?") })
        Panel {
            Link({ if (!model.busy) editing = true }) {
                Column(Modifier.weight(1f)) {
                    Text("Configuration", fontWeight = FontWeight.Bold)
                    Text(config?.summary ?: "Choose a Configuration", color = muted)
                }
                Text("Change", color = lime)
            }
        }
        SetupRaid(model, route.raid != null, roster, rosters, project.projectName)
    }
    if (editing) ConfigurationSheet(choices, config, { editing = false }) {
        model.selected = it
        editing = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigurationSheet(choices: List<Configuration>, current: Configuration?,
    close: () -> Unit, choose: (Configuration) -> Unit) {
    var selected by remember { mutableStateOf(current?.takeIf { it in choices }) }
    var name by remember { mutableStateOf(current?.name.orEmpty()) }
    var manifest by remember { mutableStateOf(current?.manifest.orEmpty()) }
    var expanded by remember { mutableStateOf(false) }
    val options = remember { current?.options.orEmpty().toList().toMutableStateList() }
    val value = Configuration(name, manifest, options.toMap())
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.imePadding().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Configuration", style = MaterialTheme.typography.titleLarge)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Seen on this Host", color = muted)
                for (item in choices + listOf(null)) {
                    val active = item == selected
                    Link({
                        selected = item
                        name = item?.name.orEmpty()
                        manifest = item?.manifest.orEmpty()
                        options.clear()
                        options.addAll(item?.options.orEmpty().toList())
                    }, if (active) greenTint else raised) {
                        Column(Modifier.weight(1f)) {
                            Text(item?.summary ?: "Other Configuration…", fontWeight = FontWeight.Bold)
                            item?.let { Text(safeLine(it.manifest), color = muted, style = MaterialTheme.typography.bodySmall) }
                        }
                        if (active) Text("✓", color = lime)
                    }
                }
                if (selected == null) {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Configuration name") })
                    OutlinedTextField(manifest, { manifest = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Absolute manifest path") })
                }
                TextButton({ expanded = !expanded }) { Text("Launch options (${options.size}) " + if (expanded) "−" else "+") }
                if (expanded) {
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
            if (!valid) Text("Enter a name, absolute path and unique option keys with values.", color = amber)
            Button({ choose(value) }, Modifier.fillMaxWidth(), enabled = valid) { Text("Use Configuration") }
        }
    }
}
