package io.github.hansffu.goblins

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.sync.ConnectionManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val draftMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Operation ADD COLUMN instance TEXT")
        db.execSQL("""CREATE TABLE Draft (entry TEXT NOT NULL, instance TEXT NOT NULL, goblin TEXT NOT NULL,
            thread TEXT NOT NULL, body TEXT NOT NULL, subject TEXT, parent TEXT, seen TEXT,
            failed INTEGER NOT NULL, suggestion INTEGER NOT NULL, PRIMARY KEY(entry,instance,goblin,thread))""")
    }
}

@Entity(primaryKeys = ["entry", "instance", "goblin", "thread"])
internal data class Draft(
    val entry: String, val instance: String, val goblin: String, val thread: String,
    val body: String = "", val subject: String? = null, val parent: String? = null,
    val seen: String? = null, val failed: Boolean = false, val suggestion: Boolean = false,
) {
    val title get() = subject ?: plain(body.lineSequence().first()).take(100)
    val route get() = ThreadPage(entry, instance, goblin, thread)
}

internal fun Draft.answeredSinceEdit(thread: Conversation): Boolean {
    if (body.isBlank() || seen == null || !thread.completeTail) return false
    val question = thread.messages.find { it.id.remote == (parent ?: seen) && it.question } ?: return false
    val answer = thread.answerTo(question) ?: return false
    return thread.messages.dropWhile { it.id.remote != seen }.drop(1).contains(answer)
}

@Dao
internal interface Drafts {
    @Query("SELECT * FROM Draft") suspend fun all(): List<Draft>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(draft: Draft)
    @Delete suspend fun remove(draft: Draft)
    @Query("DELETE FROM Draft WHERE entry NOT IN (:entries)") fun prune(entries: List<String>)
}

internal class ConversationModel(val manager: ConnectionManager, private val dao: Drafts? = null) : ViewModel() {
    private val drafts = mutableStateMapOf<ThreadPage, Draft>()
    private val lock = Mutex()
    var ready by mutableStateOf(dao == null)
    val sending = mutableStateMapOf<ThreadPage, Draft>()
    val notices = mutableStateMapOf<Profile, String>()
    private val expiration = mutableMapOf<Profile, Job>()
    val changing = mutableStateMapOf<Profile, Boolean>()
    val accepted = mutableStateMapOf<ThreadPage, Delivery.Sent>()

    init {
        if (dao != null) viewModelScope.launch {
            dao.all().forEach { drafts[it.route] = it }
            ready = true
        }
    }

    fun draft(route: ThreadPage) = drafts[route] ?: Draft(route.entry, route.instance, route.goblin, route.thread)

    fun edit(value: Draft) {
        drafts[value.route] = value
        if (dao != null && value.route !in sending) viewModelScope.launch {
            lock.withLock {
                if (drafts[value.route] != value || value.route in sending) return@withLock
                if (value.body.isEmpty() && value.parent == null && value.subject == null) dao.remove(value)
                else dao.save(value)
            }
        }
    }

    fun recover(expected: Draft, reply: ShadeDraft, seen: String?, notifications: Notifications) {
        val route = expected.route
        if (dao == null || ThreadPage(reply.entry, reply.instance, reply.goblin, reply.thread) != route) return
        viewModelScope.launch {
            lock.withLock {
                if (!ready || route in sending || draft(route) != expected) return@withLock
                val next = expected.copy(body = reply.body, parent = reply.parent,
                    seen = reply.parent ?: seen, failed = false, suggestion = false)
                // Reserve the composer before suspending. Edits and sends wait for
                // this write, and the recovered row stays until the draft is durable.
                drafts[route] = next
                withContext(NonCancellable) {
                    if (expected.body.isNotEmpty() &&
                        (expected.body != next.body || expected.parent != next.parent)) {
                        notifications.keepExisting(expected)
                    }
                    dao.save(next)
                    notifications.consume(reply)
                }
            }
        }
    }

    fun clear(value: Draft) = edit(Draft(value.entry, value.instance, value.goblin, value.thread))

    fun submit(value: Draft, thread: Conversation?, guard: () -> Boolean = { true },
        unconfirmed: () -> Unit = {}, created: (String) -> Unit = {}) {
        val route = value.route
        if (!ready || route in sending || value.body.isBlank() ||
            value.seen != thread?.latest?.id?.remote || route.thread != thread?.id?.remote.orEmpty()) return
        if (value.suggestion && thread?.activeQuestion()?.id?.remote != value.parent) return
        sending[route] = value
        val target = Destination(route.instance, ItemId(route.entry, route.goblin), thread)
        viewModelScope.launch {
            try {
                // Finish any earlier draft write before the Room dispatch transaction consumes it.
                lock.withLock { }
                val result = manager.write(target, value.body, value.parent, value.title.takeIf { thread == null }, guard)
                sending.remove(route)
                when (result) {
                    Delivery.Blocked -> {
                        edit(value.copy(failed = false, suggestion = false))
                        unconfirmed()
                    }
                    Delivery.NotSent -> edit(value.copy(failed = true))
                    Delivery.Unconfirmed -> {
                        clear(value)
                        unconfirmed()
                    }
                    is Delivery.Sent -> {
                        clear(value)
                        if (thread == null) created(result.conversation) else accepted[route] = result
                    }
                }
            } finally {
                sending.remove(route)
            }
        }
    }

    fun change(profile: Profile, thread: Conversation? = null) {
        if (profile in changing) return
        expiration.remove(profile)?.cancel()
        changing[profile] = true
        notices.remove(profile)
        val target = Destination(profile.instance, ItemId(profile.entry, profile.goblin), thread)
        viewModelScope.launch {
            try {
                val result = if (thread == null) manager.stop(target) else manager.changeStatus(target)
                notices[profile] = when (result) {
                    is Outcome.Accepted -> when (thread?.status) {
                        null -> "Stop requested"
                        "resolved" -> "Reopened"
                        else -> "Resolved"
                    }
                    Outcome.Unconfirmed -> "Unconfirmed · waiting for the Server"
                    else -> "Couldn’t apply the change. Check the current state."
                }
                expiration[profile] = viewModelScope.launch {
                    delay(5000)
                    notices.remove(profile)
                    expiration.remove(profile)
                }
            } finally {
                changing.remove(profile)
            }
        }
    }
}
