package io.github.hansffu.goblins.notifications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.hansffu.goblins.conversation.ConversationViewModel
import io.github.hansffu.goblins.conversation.ThreadPage
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.ui.theme.muted
import kotlinx.coroutines.launch

internal val Context.notificationPreferences by preferencesDataStore("notifications",
    produceMigrations = { listOf(SharedPreferencesMigration(it, "notifications")) })
internal val dismissedSets = stringSetPreferencesKey("dismissedAlerts")
private val asked = booleanPreferencesKey("asked")

internal data class AlertSettings(val permitted: Boolean, val enabled: Set<Category>) {
    val disabled = Category.entries.filter { it != Category.COVERAGE && it !in enabled }
    val key = if (!permitted) "permission" else disabled.joinToString(",") { it.name }
}

@Composable
internal fun NotificationSettings(notifications: Notifications) {
    val settings by notifications.settings.collectAsStateWithLifecycle()
    val current = settings ?: return
    val disabled = current.disabled
    if (disabled.isEmpty()) return
    val context = LocalContext.current
    val store = context.notificationPreferences
    val prefs by notifications.bannerPreferences.collectAsStateWithLifecycle()
    val saved = prefs ?: return
    if (current.key in saved[dismissedSets].orEmpty()) return
    val scope = rememberCoroutineScope()
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifications.refresh() }
    val off = !current.permitted
    val names = disabled.map { it.label }
    val categories = if (names.size == 1) names.single() else names.dropLast(1).joinToString() + " and " + names.last()
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Text(if (off) "ⓘ Notifications are off for Goblins. You won’t be alerted when a Goblin waits on you."
                else if (disabled == listOf(Category.SUMMARY))
                    "ⓘ Notifications are off for Caught up after reconnecting. You won’t be alerted to waits that arrived while the phone was away."
                else "ⓘ Notifications are off for " + categories + ".", color = muted)
            FlowRow {
                TextButton({
                    if (off && saved[asked] != true) {
                        scope.launch {
                            store.edit { it[asked] = true }
                            request.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    } else {
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }
                }) { Text(if (off) "Turn on" else "Settings") }
                TextButton({ notifications.dismiss(current) }) { Text("Dismiss") }
            }
        }
    }
}

@Composable
internal fun RecoveredReplies(notifications: Notifications, route: ThreadPage, model: ConversationViewModel,
    draft: Draft, editable: Boolean, seen: String?) {
    val ui by model.uiState.collectAsStateWithLifecycle()
    val rows by remember(route) { notifications.drafts(route) }.collectAsStateWithLifecycle(emptyList())
    if (rows.isEmpty()) return
    var choose by remember { mutableStateOf(false) }
    TextButton({ choose = true }) { Text("Saved replies (${rows.size})") }
    if (choose) AlertDialog(onDismissRequest = { choose = false }, title = { Text("Saved replies") },
        text = {
            androidx.compose.foundation.lazy.LazyColumn {
                items(rows.size) { index ->
                    val reply = rows[index]
                    Text(reply.body)
                    FlowRow {
                        TextButton({
                            model.recover(draft, reply, seen, notifications)
                            choose = false
                        }, enabled = editable && ui.ready) {
                            Text("Use reply")
                        }
                        TextButton({ notifications.discard(reply) }) { Text("Delete") }
                    }
                }
            }
        }, confirmButton = { TextButton({ choose = false }) { Text("Close") } })
}
