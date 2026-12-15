package io.github.hansffu.goblins.navigation

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.hansffu.goblins.inbox.Review

internal class TabState(inbox: Boolean, openRoot: Boolean) {
    var inbox by mutableStateOf(inbox)
    var openRoot by mutableStateOf(openRoot)

    fun selected(target: NotificationTarget?) = if (target == null) inbox else target is Review || target == Root

    fun root(inbox: Boolean) {
        openRoot = true
        this.inbox = inbox
    }
}

@Composable
internal fun rememberTabs() = rememberSaveable(saver = androidx.compose.runtime.saveable.listSaver<TabState, Boolean>(
    save = { listOf(it.inbox, it.openRoot) },
    restore = { TabState(it[0], it[1]) },
)) { TabState(false, false) }
