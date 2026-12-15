package io.github.hansffu.goblins

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.*
import androidx.navigation.toRoute
import io.github.hansffu.goblins.domain.Overview
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.hansffu.goblins.sync.ConnectionManager.RetryTrigger
import kotlinx.coroutines.flow.*

internal class ShellModel(val store: HostsStore) : ViewModel() {
    val overview = combine(store.hosts, store.manager.connections) { rows, _ ->
        rows?.let { store.manager.overview() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

class MainActivity : ComponentActivity() {
    private val model by viewModels<ShellModel> {
        viewModelFactory { initializer { ShellModel((application as GoblinsApplication).store) } }
    }

    override fun onStart() {
        super.onStart()
        connectionLog("activity=foreground")
        model.store.notifications.refresh()
        model.store.manager.retryDisconnected(RetryTrigger.FOREGROUND)
    }

    override fun onStop() {
        connectionLog("activity=background")
        super.onStop()
    }

    private var delivery by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkBar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = darkBar, navigationBarStyle = darkBar)
        if (savedInstanceState == null) delivery = intent
        setContent {
            val overview by model.overview.collectAsStateWithLifecycle()
            val error by model.store.error.collectAsStateWithLifecycle()
            overview?.let { Shell(it, model.store, delivery) { delivery = null } }
            error?.let { message ->
                AlertDialog(onDismissRequest = {}, text = { Text(message) }, confirmButton = {
                    TextButton(onClick = { if (overview == null) finish() else model.store.error.value = null }) {
                        Text("OK")
                    }
                })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        delivery = intent
    }
}

// Explicit read-only contract for spec 06. Never dispatch a mutation from intent data.
internal fun Intent.item(): Any? {
    if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    if (action == OPEN_HOSTS) return Hosts
    if (action == OPEN_INBOX) return Root
    if (action != OPEN_ITEM) return null
    fun field(key: String) = getStringExtra(key)?.takeIf { it.isNotBlank() && it.length <= 512 }
    val profile = Profile(field("entry") ?: return null, field("instance") ?: return null,
        field("goblin") ?: return null)
    val id = field("item") ?: return null
    return when (field("kind")) {
        "conversation" -> profile.thread(id)
        "request" -> Review(profile.entry, profile.instance, profile.goblin, id, field("approval"))
        else -> null
    }
}

@Composable
private fun Shell(state: Overview, store: HostsStore, delivery: Intent?, consumed: () -> Unit) {
    var inChat by remember { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf(false) }
    val queue = viewModel { InboxModel(store.manager) }
    val chat = viewModel { ConversationModel(store.manager, store.drafts) }
    val raids = viewModel { RaidModel(store.manager) }
    var inbox by rememberSaveable { mutableStateOf(false) }
    var openRoot by rememberSaveable { mutableStateOf(false) }
    val target = remember(delivery) { delivery?.item() }
    val holder = rememberSaveableStateHolder()
    val current = if (target == null) inbox else target is Review || target == Root
    MaterialTheme(colorScheme = palette) {
        Surface(Modifier.fillMaxSize(), color = palette.background) {
            Column(Modifier.safeDrawingPadding()) {
                Box(Modifier.weight(1f)) {
                    holder.SaveableStateProvider(current) {
                        val nav = rememberNavController()
                        val top by nav.currentBackStackEntryAsState()
                        val route = top?.destination?.route?.substringBefore("/")
                        SideEffect {
                            reviewing = route == Review::class.qualifiedName
                            inChat = route == ThreadPage::class.qualifiedName || route == NewThread::class.qualifiedName || route == Setup::class.qualifiedName
                        }
                        val focus = LocalFocusManager.current
                        // An outgoing page or sheet may still dispatch a callback during animation.
                        fun ui(entry: NavBackStackEntry) = ShellUi(state, {
                            focus.clearFocus()
                            nav.navigate(it)
                        }, {
                            if (entry === nav.currentBackStackEntry &&
                                entry.lifecycle.currentState == Lifecycle.State.RESUMED &&
                                nav.previousBackStackEntry != null
                            ) nav.popBackStack()
                        })
                        NavHost(nav, startDestination = Root) {
                            composable<Root> {
                                if (current) ui(it).InboxScreen(queue, store.notifications)
                                else ui(it).HomeScreen { openRoot = true; inbox = true }
                            }
                            composable<Hosts> { entry ->
                                ui(entry).HostsScreen(store) {
                                    nav.popBackStack<Root>(inclusive = false)
                                    openRoot = true
                                    inbox = false
                                }
                            }
                            composable<AddHost> {
                                ui(it).HostEditor(viewModel { HostForm(store, null) })
                            }
                            composable<EditHost> { entry ->
                                val id = entry.toRoute<EditHost>().id
                                val old = remember(id) { state.hosts.find { it.entry.id == id }?.entry }
                                if (old == null) ui(entry).Page("Edit Host") { Text("Host removed.") }
                                else ui(entry).HostEditor(viewModel { HostForm(store, old) })
                            }
                            composable<Search> { ui(it).SearchScreen() }
                            composable<Profile> { ui(it).GoblinScreen(it.toRoute(), chat) }
                            composable<NewThread> { entry ->
                                ui(entry).NewConversation(entry.toRoute(), chat) { page ->
                                    if (nav.currentBackStackEntry === entry) nav.navigate(page) { popUpTo<NewThread> { inclusive = true } }
                                }
                            }
                            composable<ThreadPage> {
                                val page = it.toRoute<ThreadPage>()
                                ClearVisibleWait(it, page, state, store.notifications)
                                ui(it).ConversationScreen(page, chat, store.notifications)
                            }
                            composable<Review> {
                                val page = it.toRoute<Review>()
                                if (!page.history) ClearVisibleWait(it, page, state, store.notifications)
                                ui(it).RequestScreen(page, queue)
                            }
                            composable<RaidPage> { ui(it).RaidScreen(it.toRoute(), raids) }
                            composable<ActivityPage> { ui(it).RaidActivity(it.toRoute(), raids) }
                            composable<Member> { ui(it).MemberSheet(it.toRoute(), raids) }
                            composable<Invite> { ui(it).InviteScreen(it.toRoute(), raids) }
                            composable<Projects> {
                                val context = androidx.compose.ui.platform.LocalContext.current
                                ui(it).ProjectScreen(it.toRoute(), viewModel { ProjectsModel(context, store.manager) })
                            }
                            composable<Setup> { entry ->
                                ui(entry).SetupScreen(entry.toRoute(), viewModel { SetupModel(store.manager) }, chat) { page ->
                                    if (nav.currentBackStackEntry === entry) {
                                        nav.popBackStack<Root>(inclusive = false)
                                        if (page != Root) nav.navigate(page)
                                    }
                                }
                            }
                        }
                        LaunchedEffect(delivery, openRoot) {
                            delivery?.getStringExtra("staleGroup")?.let(store.notifications::clearNote)
                            if (target != null || openRoot) nav.popBackStack<Root>(inclusive = false)
                            if (target is ThreadPage) nav.navigate(Profile(target.entry, target.instance, target.goblin))
                            if (target != null && target != Root) nav.navigate(target)
                            inbox = current
                            openRoot = false
                            consumed()
                        }
                    }
                }
                if (!reviewing && (!inChat || WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) == 0))
                    Tabs(current, state.waiting.size) { inbox = it }
            }
        }
    }
}

internal class ShellUi(val state: Overview, val open: (Any) -> Unit, val back: () -> Unit)

@Composable
private fun ClearVisibleWait(entry: NavBackStackEntry, page: Any, overview: Overview, notifications: Notifications) {
    val wait = overview.visibleWait(page) ?: return
    LaunchedEffect(entry, page, wait) {
        entry.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            notifications.opened(page, wait)
        }
    }
}
