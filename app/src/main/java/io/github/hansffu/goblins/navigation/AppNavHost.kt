package io.github.hansffu.goblins.navigation

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.*
import androidx.navigation.toRoute
import io.github.hansffu.goblins.conversation.*
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.home.HomeLinks
import io.github.hansffu.goblins.home.HomeScreen
import io.github.hansffu.goblins.home.homeGraph
import io.github.hansffu.goblins.hosts.AddHost
import io.github.hansffu.goblins.hosts.EditHost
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
@OptIn(ExperimentalLayoutApi::class)
internal fun AppNavHost(state: Overview, store: HostsStore, delivery: Intent?, consumed: () -> Unit) {
    val queue = viewModel { InboxViewModel(store.manager) }
    val chat = viewModel { ConversationViewModel(store.manager, store.drafts) }
    val raids = viewModel { RaidViewModel(store.manager) }
    val nav = rememberNavController()
    val top by nav.currentBackStackEntryAsState()
    val terminal = top?.destination?.hasRoute<TerminalPage>() == true
    // A tab reset would discard entry-scoped edits or the result of a pending Run.
    val form = top?.destination?.let { it.hasRoute<Setup>() || it.hasRoute<AddHost>() || it.hasRoute<EditHost>() } == true
    val showTabs = !terminal && !form && !WindowInsets.isImeVisible
    // Terminal reserves system bars only when its own controls are visible.
    val insets = when {
        terminal -> WindowInsets.displayCutout.union(WindowInsets.ime)
        showTabs -> WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        else -> WindowInsets.safeDrawing
    }
    val focus = LocalFocusManager.current
    fun reset(tab: TabRoot) {
        focus.clearFocus()
        // A new entry also drops the overview's saved filter and scroll on reselection.
        nav.navigate(tab) { popUpTo<TabRoot> { inclusive = true } }
    }
    MaterialTheme(colorScheme = palette) {
        Surface(Modifier.fillMaxSize(), color = palette.background) {
            Column(Modifier.windowInsetsPadding(insets)) {
                Box(Modifier.weight(1f)) {
                    TabGraph(nav, state, store, queue, chat, raids, ::reset)
                }
                if (showTabs) {
                    val tab = top?.let { nav.getBackStackEntry<TabRoot>().toRoute<TabRoot>() }
                    Tabs(tab?.inbox == true, state) { reset(TabRoot(it)) }
                }
            }
        }
    }
    LaunchedEffect(delivery) {
        delivery ?: return@LaunchedEffect
        delivery.getStringExtra("staleGroup")?.let(store.notifications::clearNote)
        delivery.item()?.let { target ->
            reset(target.parentTab())
            if (target != Root) nav.navigate(target)
        }
        consumed()
    }
}

@Composable
private fun TabGraph(
    nav: NavHostController, state: Overview, store: HostsStore,
    queue: InboxViewModel, chat: ConversationViewModel, raids: RaidViewModel,
    reset: (TabRoot) -> Unit,
) {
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
    NavHost(nav, startDestination = TabRoot()) {
        composable<TabRoot> { entry ->
            if (entry.toRoute<TabRoot>().inbox) InboxScreen(overview, queue, InboxLinks(::navigate), store.notifications)
            else HomeScreen(overview, HomeLinks(::navigate)) {
                reset(TabRoot(inbox = true))
            }
        }
        hostsGraph({ overview }, ::back, store, ::navigate) {
            reset(TabRoot())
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
                nav.popBackStack<TabRoot>(inclusive = false)
                if (page != Root) nav.navigate(page)
            }
        }
    }
}
