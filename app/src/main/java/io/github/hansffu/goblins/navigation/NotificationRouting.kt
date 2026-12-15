package io.github.hansffu.goblins.navigation

import android.content.Intent
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import io.github.hansffu.goblins.conversation.Profile
import io.github.hansffu.goblins.conversation.thread
import io.github.hansffu.goblins.domain.Overview
import io.github.hansffu.goblins.hosts.Hosts
import io.github.hansffu.goblins.inbox.Review
import io.github.hansffu.goblins.notifications.*

// Explicit read-only contract for spec 06. Never dispatch a mutation from intent data.
internal fun Intent.item(): NotificationTarget? {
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
internal fun ClearVisibleWait(entry: NavBackStackEntry, page: NotificationTarget, overview: Overview, notifications: Notifications) {
    val wait = overview.visibleWait(page) ?: return
    LaunchedEffect(entry, page, wait) {
        entry.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            notifications.opened(page, wait)
        }
    }
}
