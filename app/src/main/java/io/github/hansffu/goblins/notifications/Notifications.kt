package io.github.hansffu.goblins.notifications

import android.app.Notification
import android.app.RemoteInput
import android.content.*
import android.content.res.Configuration
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import io.github.hansffu.goblins.conversation.ThreadPage
import io.github.hansffu.goblins.conversation.route
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.hosts.HostsStore
import io.github.hansffu.goblins.navigation.NotificationTarget
import io.github.hansffu.goblins.persistence.Draft
import io.github.hansffu.goblins.persistence.NotificationDatabase
import io.github.hansffu.goblins.persistence.ShadeDraft
import io.github.hansffu.goblins.persistence.WaitRecord
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private data class Posted(val row: ShadeItem, val token: String, val groupChannel: Category, val config: Pair<Float, Int>)

internal class Notifications(context: Context, private val store: HostsStore, private val scope: CoroutineScope) {
    private val shade = Shade(context)
    private val manager = store.manager
    private val dao = Room.databaseBuilder(context, NotificationDatabase::class.java, "notifications.db")
        .build().notifications()
    private val lock = Mutex()
    private val posted = mutableMapOf<String, Posted>()
    private val summaries = mutableMapOf<String, ServerGroup>()
    private val sending = mutableMapOf<String, String>()
    private val refused = mutableMapOf<String, String>()
    private val notes = mutableMapOf<String, String>()
    private val connected = mutableSetOf<String>()
    private var missing = emptyList<String>()
    private val refresh = MutableStateFlow(0)
    private val preferences = context.notificationPreferences
    // Restore the banner on the first layout so Back does not clamp the saved Inbox scroll.
    val bannerPreferences = preferences.data.stateIn(scope, SharingStarted.Lazily, null)
    val settings = MutableStateFlow<AlertSettings?>(null)

    fun dismiss(current: AlertSettings) {
        scope.launch {
            preferences.edit {
                if (settings.value == current) it[dismissedSets] = it[dismissedSets].orEmpty() + current.key
            }
        }
    }
    fun refresh() {
        store.background.refresh()
        refresh.update { it + 1 }
    }

    init {
        shade.register()
        scope.launch {
            settings.filterNotNull().map { it.disabled.isEmpty() }.distinctUntilChanged().collect { allEnabled ->
                if (allEnabled) preferences.edit { it.remove(dismissedSets) }
            }
        }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }, IntentFilter().apply {
            addAction(android.app.NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
            addAction(android.app.NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
        }, Context.RECEIVER_NOT_EXPORTED)
        context.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = refresh()
            override fun onLowMemory() = Unit
        })
        scope.launch {
            // The old process's action tokens no longer authorize anything.
            shade.system.activeNotifications.filter { it.id == 1 }.forEach { shade.system.cancel(it.tag, 1) }
            combine(store.hosts.filterNotNull(), manager.connections, manager.unconfirmed, refresh) { _, _, _, _ -> Unit }
                .collect { lock.withLock { sync() } }
        }
    }

    fun drafts(page: ThreadPage) = dao.drafts(page.entry, page.instance, page.goblin, page.thread)
    suspend fun keepExisting(value: Draft) = withContext(Dispatchers.IO) {
        dao.keep(ShadeDraft(UUID.randomUUID().toString(), value.entry, value.instance,
            value.goblin, value.thread, value.body, value.parent))
    }
    suspend fun consume(draft: ShadeDraft) = dao.discard(draft)
    fun discard(draft: ShadeDraft) { scope.launch { consume(draft) } }

    // SystemUI can silently shed rapid updates (notably Sending → refusal).
    // Reconcile only still-present older versions. Never replay an action or
    // recreate a notification the Human has dismissed.
    private val updates = NotificationCorrections<Notification>()
    private var reconciliation: Job? = null

    private fun post(tag: String, notification: Notification) {
        updates.cancel(tag)
        if (notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0) {
            val version = UUID.randomUUID().toString()
            notification.extras.putString("goblins.delivery", version)
            updates.track(tag, version, notification)
            if (reconciliation == null) reconciliation = scope.launch { reconcile() }
        }
        notifySystem(tag, notification)
    }

    private suspend fun reconcile() {
        while (true) {
            delay(1_250)
            lock.withLock {
                val visible = shade.system.activeNotifications.associate {
                    it.tag to it.notification.extras.getString("goblins.delivery")
                }
                val next = updates.next(visible)
                if (next == null) {
                    reconciliation = null
                    return
                }
                notifySystem(next.first, next.second)
            }
        }
    }

    private fun cancel(tag: String) {
        updates.cancel(tag)
        shade.system.cancel(tag, 1)
    }

    private fun notifySystem(tag: String, notification: Notification) {
        try {
            shade.system.notify(tag, 1, notification)
        } catch (_: SecurityException) {
            settings.value = AlertSettings(shade.system.areNotificationsEnabled(), shade.enabled())
        }
    }

    private fun sync() {
        val state = manager.overview()
        val allowed = shade.enabled()
        settings.value = AlertSettings(shade.system.areNotificationsEnabled(), allowed)
        val saved = dao.records().associateBy { it.key }.toMutableMap()
        val entries = state.hosts.map { it.entry.id }
        dao.prune(entries)
        val active = state.connected.map { it.entry.id }.toSet()
        notes.entries.removeAll { (tag, entry) ->
            (entry !in active).also { if (it) cancelNote(tag) }
        }
        val visible = mutableSetOf<String>()
        val groups = mutableSetOf<String>()
        connected.retainAll(entries.toSet())
        for (host in state.hosts) {
            val entry = host.entry.id
            val live = host.live
            if (live == null) {
                connected.remove(entry)
                continue
            }
            // Don't use a partial first mailbox as evidence that questions ended.
            if (live.mailbox != MailboxFreshness.CURRENT && entry !in connected) continue
            val joining = connected.add(entry)
            val rows = mutableListOf<Pair<WaitRecord, ShadeItem>>()
            for (item in host.waiting) {
                val previous = saved.remove(item.waitKey)
                val record = item.record(previous)
                if (record.dismissed || item.category !in allowed) {
                    // A known suppressed wait is restored silently on re-enable.
                    if (previous != record) dao.put(record.copy(removed = true))
                    continue
                }
                val status = sending[record.stretch] ?: when {
                    manager.unconfirmed.value.values.any(item::matches) ->
                        "Unconfirmed · Open to check before trying again."
                    else -> refused[record.stretch]
                }
                rows += record to ShadeItem(item, host.entry.label, live.instance, record.stretch,
                    status, record.stretch in sending)
            }
            val catchUp = joining && rows.any { !it.first.alerted && !it.first.removed }
            // An orphaned child can cause Android to post an audible cross-Server
            // summary. Keep the header until even the last visible wait is gone.
            val group = serverGroup(rows.map { it.second.item.category }, Category.SUMMARY in allowed)
                ?: continue
            groups.add(entry)
            if (summaries[entry] != group || group.alerts(catchUp)) {
                post("group:$entry", shade.summary(host.entry, group, catchUp))
                summaries[entry] = group
            }
            for ((record, row) in rows) {
                visible.add(record.stretch)
                val old = posted[record.stretch]
                val config = shade.scale to shade.width
                if (old == null || !old.row.sameDisplay(row) || old.groupChannel != group.channel || old.config != config) {
                    val next = Posted(row, UUID.randomUUID().toString(), group.channel, config)
                    post(record.stretch, shade.item(row, next.token, !record.alerted && !record.removed && !joining, grouped = true))
                    posted[record.stretch] = next
                }
                if (!record.alerted || record.removed) dao.put(record.copy(alerted = true, removed = false))
            }
        }
        for (record in saved.values) {
            val host = state.hosts.find { it.entry.id == record.entry }
            when {
                host == null || host.entry.id in connected && (!record.thread || host.live?.mailbox == MailboxFreshness.CURRENT) -> {
                    dao.remove(record)
                    refused.remove(record.stretch)
                }
                !record.removed -> dao.put(record.copy(removed = true))
            }
        }
        for (tag in posted.keys - visible) {
            cancel(tag)
            posted.remove(tag)
        }
        for (entry in summaries.keys - groups) {
            cancel("group:$entry")
            summaries.remove(entry)
        }
        val unavailable = state.hosts.filter { it.needsAttention && Category.COVERAGE in allowed }.map { it.entry.label }
        if (missing != unavailable) {
            if (unavailable.isEmpty()) cancel("coverage")
            else post("coverage", shade.coverage(unavailable))
            missing = unavailable
        }
    }

    suspend fun opened(page: NotificationTarget, seen: VisibleWait) = withContext(Dispatchers.IO) {
        lock.withLock {
            val state = manager.overview()
            if (state.visibleWait(page) != seen) return@withLock
            val item = state.waiting.first { it.waitKey == seen.key }
            val old = dao.records().find { it.key == seen.key }
            ensureActive()
            dao.put(item.record(old).copy(dismissed = true))
            sync()
        }
    }

    fun receive(intent: Intent, finish: () -> Unit) {
        scope.launch {
            // A Server may take longer than Android allows a broadcast to run.
            // Let the application scope own the rest of an admitted operation.
            val processing = scope.launch { handle(intent) }
            try {
                withTimeoutOrNull(8_000) { processing.join() }
            } finally { finish() }
        }
    }

    private fun cancelNote(tag: String) {
        cancel(tag)
        cancel("group:$tag")
    }

    fun clearNote(tag: String) {
        scope.launch {
            lock.withLock {
                if (notes.remove(tag) != null) cancelNote(tag)
            }
        }
    }

    private suspend fun handle(intent: Intent) {
        val path = intent.data?.pathSegments ?: return
        if (intent.action == "clearNote") {
            val tag = path.singleOrNull() ?: return
            lock.withLock { if (notes.remove(tag) != null) cancelNote(tag) }
            return
        }
        if (path.size < 3) return
        val (token, verb, stretch) = path
        if (intent.action != verb) return
        val text = if (verb == REPLY) {
            if (path.size != 8 || path.any(String::isBlank)) return
            RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY)?.toString()
                ?.takeIf { it.isNotBlank() } ?: return
        } else null
        // Even an obsolete token can preserve text, but only in its original
        // conversation. Quick choices use the trusted current row below.
        var saved = text?.let { ShadeDraft(token, path[3], path[4], path[5], path[6], it, path[7]) }
        if (saved != null) {
            intent.putExtra("entry", path[3]).putExtra("instance", path[4]).putExtra("goblin", path[5])
                .putExtra("item", path[6]).putExtra("parent", path[7]).putExtra("kind", "conversation")
                .putExtra("stretch", stretch)
        }
        var body = ""
        val row = lock.withLock {
            val record = dao.records().find { it.stretch == stretch }
            if (verb == "dismiss") {
                if (record != null) dao.put(record.copy(dismissed = true))
                refresh()
                return
            }
            val post = posted[stretch]
            val row = post?.row
            val host = manager.overview().connected.find { it.entry.id == intent.getStringExtra("entry") }
            val current = host?.waiting?.singleOrNull { it.evidence() == row?.item?.evidence() }
            if (post?.token != token || row == null || record?.dismissed != false ||
                post.config != (shade.scale to shade.width) || row.item.category !in shade.enabled() ||
                !row.quick(shade.scale, shade.width) || row.instance != host?.live?.instance ||
                current == null || stretch in sending ||
                manager.unconfirmed.value.values.any(row.item::matches)) {
                saved?.let(dao::keep)
                stale(intent, host, text != null)
                return
            }
            body = when {
                row.item.request != null && verb in listOf("approve", "deny") -> ""
                row.item.request != null -> return
                verb == REPLY -> text ?: return
                else -> row.choices(shade.scale).getOrNull(verb.removePrefix("choice").toIntOrNull() ?: return) ?: return
            }
            if (body.isNotEmpty()) {
                saved = ShadeDraft(token, current.id.entry, row.instance, current.goblin.id.remote,
                    current.id.remote, body, current.conversation?.latest?.id?.remote)
                saved?.let(dao::keep)
            }
            sending[stretch] = when (verb) {
                "approve" -> "Sending approval…"
                "deny" -> "Sending denial…"
                else -> "Sending your reply…"
            }
            sync()
            // Pass the latest matching item to the shared final pre-write guard.
            row.copy(item = current)
        }
        val result = manager.act(row.instance, row.item, body, row.item.request?.let { verb == "approve" })
        lock.withLock {
            sending.remove(stretch)
            if (result != Outcome.Rejected) saved?.let { dao.discard(it) }
            if (result == Outcome.Rejected) {
                val host = manager.overview().connected.find { it.entry.id == row.item.id.entry }
                if (host == null || host.waiting.none { it.evidence() == row.item.evidence() }) stale(intent, host, body.isNotEmpty())
                else refused[stretch] = when {
                    body.isEmpty() -> "Not sent. Open the request to try again."
                    store.drafts.all().any { it.route == ThreadPage(row.item.id.entry, row.instance,
                        row.item.goblin.id.remote, row.item.id.remote) && it.body.isNotEmpty() } ->
                        "Not sent. Saved next to your earlier draft. Choose one in the conversation."
                    else -> "Not sent. Your reply is saved as a draft in the conversation."
                }
            }
            sync()
        }
    }

    private fun stale(intent: Intent, host: HostOverview?, draft: Boolean) {
        if (host == null) return
        val id = intent.getStringExtra("item")
        val request = host.live?.requests?.find { it.id.remote == id && it.approval == intent.getStringExtra("approval") }
        val thread = host.conversations.find { it.id.remote == id }
        val reason = when {
            intent.getStringExtra("kind") == "conversation" -> when {
                thread?.answered == true -> "Already answered"
                thread?.latest?.id?.remote != null && thread.latest?.id?.remote != intent.getStringExtra("parent") ->
                    "${intent.getStringExtra("noticeName")} wrote again, so your reply wasn’t sent"
                else -> "Conversation changed"
            }
            request?.approved != null -> "Already decided"
            request?.state == "withdrawn" -> "Withdrawn"
            else -> "Request changed"
        }
        val category = if (intent.getStringExtra("kind") == "conversation") Category.QUESTIONS else Category.REQUESTS
        if (category in shade.enabled()) {
            // Keep stale notices out of the waiting count. Their private header
            // and child share a channel, timeout, open target and dismissal.
            val original = intent.getStringExtra("stretch") ?: return
            val tag = "stale:$original"
            notes[tag] = host.entry.id
            post("group:$tag", shade.stale(intent, category, reason, draft, tag, header = true))
            post(tag, shade.stale(intent, category, reason, draft, tag))
        }
    }
}
