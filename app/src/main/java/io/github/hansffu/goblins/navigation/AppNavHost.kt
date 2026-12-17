package io.github.hansffu.goblins.navigation

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.*
import io.github.hansffu.goblins.conversation.*
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.home.HomeLinks
import io.github.hansffu.goblins.home.HomeScreen
import io.github.hansffu.goblins.home.homeGraph
import io.github.hansffu.goblins.hosts.HostsStore
import io.github.hansffu.goblins.hosts.hostsGraph
import io.github.hansffu.goblins.inbox.*
import io.github.hansffu.goblins.raids.RaidViewModel
import io.github.hansffu.goblins.raids.raidsGraph
import io.github.hansffu.goblins.setup.Setup
import io.github.hansffu.goblins.setup.setupGraph
import io.github.hansffu.goblins.ui.components.Tabs
import io.github.hansffu.goblins.ui.theme.palette

@Composable
internal fun AppNavHost(state: Overview, store: HostsStore, delivery: Intent?, consumed: () -> Unit) {
    var inChat by remember { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf(false) }
    val queue = viewModel { InboxViewModel(store.manager) }
    val chat = viewModel { ConversationViewModel(store.manager, store.drafts) }
    val raids = viewModel { RaidViewModel(store.manager) }
    val tabs = rememberTabs()
    val target = remember(delivery) { delivery?.item() }
    val holder = rememberSaveableStateHolder()
    val current = tabs.selected(target)
    MaterialTheme(colorScheme = palette) {
        Surface(Modifier.fillMaxSize(), color = palette.background) {
            Column(Modifier.safeDrawingPadding()) {
                Box(Modifier.weight(1f)) {
                    holder.SaveableStateProvider(current) {
                        TabGraph(current, state, store, queue, chat, raids, tabs, delivery, target, consumed) { review, chatPage ->
                            reviewing = review
                            inChat = chatPage
                        }
                    }
                }
                if (!reviewing && (!inChat || WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) == 0))
                    Tabs(current, state) { tabs.inbox = it }
            }
        }
    }
}

@Composable
private fun TabGraph(
    current: Boolean, state: Overview, store: HostsStore,
    queue: InboxViewModel, chat: ConversationViewModel, raids: RaidViewModel, tabs: TabState,
    delivery: Intent?, target: NotificationTarget?, consumed: () -> Unit,
    chrome: (Boolean, Boolean) -> Unit,
) {
    val nav = rememberNavController()
    val top by nav.currentBackStackEntryAsState()
    val destination = top?.destination
    SideEffect {
        chrome(destination?.hasRoute<Review>() == true || destination?.hasRoute<TerminalPage>() == true, destination?.let {
            it.hasRoute<ThreadPage>() || it.hasRoute<NewThread>() || it.hasRoute<Setup>()
        } == true)
    }
    val focus = LocalFocusManager.current
    val overview by rememberUpdatedState(state)
    fun navigate(page: AppDestination) {
        focus.clearFocus()
        nav.navigate(page)
    }
    // Ignore Back from a sheet or page that is already leaving.
    fun back(entry: NavBackStackEntry) {
        if (entry === nav.currentBackStackEntry && entry.lifecycle.currentState == Lifecycle.State.RESUMED &&
            nav.previousBackStackEntry != null) nav.popBackStack()
    }
    NavHost(nav, startDestination = Root) {
        composable<Root> {
            if (current) InboxScreen(overview, queue, InboxLinks(::navigate), store.notifications)
            else HomeScreen(overview, HomeLinks(::navigate)) {
                tabs.root(true)
            }
        }
        hostsGraph({ overview }, ::back, store, ::navigate) {
            nav.popBackStack<Root>(inclusive = false)
            tabs.root(false)
        }
        homeGraph({ overview }, ::back, ::navigate)
        conversationGraph({ overview }, ::back, chat, store.manager, store.notifications, ::navigate,
            { nav.previousBackStackEntry }) { entry, page ->
            if (nav.currentBackStackEntry === entry) nav.navigate(page) { popUpTo<NewThread> { inclusive = true } }
        }
        inboxGraph({ overview }, ::back, queue, store.notifications, ::navigate)
        raidsGraph({ overview }, ::back, raids, ::navigate)
        setupGraph({ overview }, ::back, store, chat, ::navigate) { entry, page ->
            if (nav.currentBackStackEntry === entry) {
                nav.popBackStack<Root>(inclusive = false)
                if (page != Root) nav.navigate(page)
            }
        }
    }
    LaunchedEffect(delivery, tabs.openRoot) {
        delivery?.getStringExtra("staleGroup")?.let(store.notifications::clearNote)
        if (target != null || tabs.openRoot) nav.popBackStack<Root>(inclusive = false)
        if (target is ThreadPage) nav.navigate(Profile(target.entry, target.instance, target.goblin))
        if (target != null && target != Root) nav.navigate(target)
        tabs.inbox = current
        tabs.openRoot = false
        consumed()
    }
}
