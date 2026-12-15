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
import androidx.navigation.NavBackStackEntry
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.*
import androidx.navigation.toRoute
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.flow.*

internal class ShellModel(manager: ConnectionManager) : ViewModel() {
    val overview = manager.connections.map { Overview(manager.entries, it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000),
            Overview(manager.entries, manager.connections.value))
}

class MainActivity : ComponentActivity() {
    private val model by viewModels<ShellModel> {
        viewModelFactory { initializer { ShellModel((application as GoblinsApplication).manager) } }
    }
    private var delivery by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkBar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = darkBar, navigationBarStyle = darkBar)
        if (savedInstanceState == null) delivery = intent
        setContent {
            val overview by model.overview.collectAsStateWithLifecycle()
            Shell(overview, delivery) { delivery = null }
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
    if (action != "io.github.hansffu.goblins.OPEN_ITEM") return null
    fun field(key: String) = getStringExtra(key)?.takeIf { it.isNotBlank() && it.length <= 512 }
    val profile = Profile(field("entry") ?: return null, field("instance") ?: return null,
        field("goblin") ?: return null)
    val id = field("item") ?: return null
    return when (field("kind")) {
        "conversation" -> profile.thread(id)
        "request" -> Review(profile.entry, profile.instance, profile.goblin, id)
        else -> null
    }
}

@Composable
private fun Shell(state: Overview, delivery: Intent?, consumed: () -> Unit) {
    var inbox by rememberSaveable { mutableStateOf(false) }
    var openRoot by rememberSaveable { mutableStateOf(false) }
    val target = remember(delivery) { delivery?.item() }
    val holder = rememberSaveableStateHolder()
    val current = if (target == null) inbox else target is Review
    MaterialTheme(colorScheme = palette) {
        Surface(Modifier.fillMaxSize(), color = palette.background) {
            Column(Modifier.safeDrawingPadding()) {
                Box(Modifier.weight(1f)) {
                    holder.SaveableStateProvider(current) {
                        val nav = rememberNavController()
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
                                if (current) ui(it).InboxScreen()
                                else ui(it).HomeScreen { openRoot = true; inbox = true }
                            }
                            composable<Hosts> { ui(it).HostsScreen() }
                            composable<AddHost> { ui(it).AddHostScreen() }
                            composable<Search> { ui(it).SearchScreen() }
                            composable<Profile> { ui(it).GoblinScreen(it.toRoute()) }
                            composable<ThreadPage> { ui(it).ConversationScreen(it.toRoute()) }
                            composable<Review> { ui(it).RequestScreen(it.toRoute()) }
                            composable<RaidPage> { ui(it).RaidScreen(it.toRoute()) }
                            composable<ActivityPage> { ui(it).RaidActivity(it.toRoute()) }
                            composable<Member> { ui(it).MemberSheet(it.toRoute()) }
                            composable<Invite> { ui(it).InviteScreen(it.toRoute()) }
                            composable<Projects> { ui(it).ProjectScreen(it.toRoute()) }
                            composable<Setup> { ui(it).SetupScreen(it.toRoute()) }
                        }
                        LaunchedEffect(delivery, openRoot) {
                            if (target != null || openRoot) nav.popBackStack<Root>(inclusive = false)
                            if (target is ThreadPage) nav.navigate(Profile(target.entry, target.instance, target.goblin))
                            if (target != null) nav.navigate(target)
                            inbox = current
                            openRoot = false
                            consumed()
                        }
                    }
                }
                Tabs(current, state.waiting.size) { inbox = it }
            }
        }
    }
}

internal class ShellUi(val state: Overview, val open: (Any) -> Unit, val back: () -> Unit)
