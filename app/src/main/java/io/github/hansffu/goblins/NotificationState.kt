package io.github.hansffu.goblins

import androidx.room.*
import io.github.hansffu.goblins.domain.*
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest
import java.util.UUID

// The instance guards a gesture but a restart by itself isn't evidence of a new wait.
internal fun digest(vararg parts: String): String {
    val bytes = parts.joinToString("") { "${it.length}:$it" }.toByteArray()
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

internal val WaitingItem.waitKey get() = digest(id.entry, goblin.id.remote, id.remote,
    if (request != null) "request" else "conversation", request?.approval.orEmpty())

@Entity
internal data class WaitRecord(
    @PrimaryKey val key: String, val entry: String, val thread: Boolean,
    val stretch: String = UUID.randomUUID().toString(),
    val lastAnswer: String? = null, val changed: Long = 0,
    val alerted: Boolean = false, val dismissed: Boolean = false, val removed: Boolean = false,
)

internal fun WaitingItem.record(previous: WaitRecord?): WaitRecord {
    val answer = conversation?.messages?.lastOrNull { it.fromHuman }?.id?.remote
    val changed = conversation?.changedAt ?: 0
    if (previous != null && previous.key == waitKey &&
        (answer == null || previous.lastAnswer == answer) && changed == previous.changed) return previous
    return WaitRecord(waitKey, id.entry, conversation != null, lastAnswer = answer, changed = changed)
}

@Entity
internal data class ShadeDraft(@PrimaryKey val token: String, val entry: String, val instance: String,
    val goblin: String, val thread: String, val body: String, val parent: String?)

@Dao
internal interface NotificationDao {
    @Query("SELECT * FROM WaitRecord") fun records(): List<WaitRecord>
    @Upsert fun put(record: WaitRecord)
    @Delete fun remove(record: WaitRecord)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun keep(draft: ShadeDraft)
    @Query("SELECT * FROM ShadeDraft WHERE entry=:entry AND instance=:instance AND goblin=:goblin AND thread=:thread")
    fun drafts(entry: String, instance: String, goblin: String, thread: String): Flow<List<ShadeDraft>>
    @Delete suspend fun discard(draft: ShadeDraft)
    @Query("DELETE FROM ShadeDraft WHERE entry NOT IN (:entries)") fun prune(entries: List<String>)
}

@Database(entities = [WaitRecord::class, ShadeDraft::class], version = 1, exportSchema = false)
internal abstract class NotificationDatabase : RoomDatabase() {
    abstract fun notifications(): NotificationDao
}

internal enum class Category(val label: String, val description: String) {
    QUESTIONS("Questions", "When a Goblin asks you something"),
    REQUESTS("Host requests", "Packages, port forwards, Docker and dev shell"),
    COMMANDS("Host commands", "Commands a Goblin wants to run on a Host"),
    SUMMARY("Caught up after reconnecting", "Things waiting when you connect"),
    COVERAGE("Notification coverage", "When notifications from a Server may be missing"),
}

// Keep the Android group intact even when the catch-up channel is muted.
// Only categories of visible children may carry the silent summary.
internal data class ServerGroup(val channel: Category, val count: Int) {
    fun alerts(catchUp: Boolean) = catchUp && channel == Category.SUMMARY
}

internal fun serverGroup(visible: List<Category>, catchUpEnabled: Boolean): ServerGroup? {
    if (visible.isEmpty()) return null
    val channel = if (catchUpEnabled) Category.SUMMARY else
        listOf(Category.QUESTIONS, Category.REQUESTS, Category.COMMANDS).first { it in visible }
    return ServerGroup(channel, visible.size)
}

internal val WaitingItem.category get() = when (request?.kind) {
    null -> Category.QUESTIONS
    RequestKind.HOST_COMMAND -> Category.COMMANDS
    else -> Category.REQUESTS
}

internal data class ShadeItem(val item: WaitingItem, val host: String, val instance: String,
    val stretch: String, val status: String? = null, val sending: Boolean = false) {
    val context = listOfNotNull(host, item.goblin.project?.projectName, item.goblin.branch)
        .joinToString(" › ") { plain(it) } + (item.goblin.raid?.let { " · ${plain(it.name)}" } ?: "")
    val question = item.conversation?.latest
    val ask = question?.body ?: item.request?.detail.orEmpty()

    fun quick(scale: Float, width: Int): Boolean {
        val g = item.goblin
        fun simple(value: String) = value.isNotBlank() && value.all { it.code in 32..126 }
        if (status != null || scale > 1.3f || width < 360 ||
            g.phase != SessionPhase.RUNNING || g.project == null ||
            !listOfNotNull(g.agentName, g.project?.projectName, g.branch, g.raid?.name).all(::simple)) return false
        return item.request?.let { it.quick && (it.kind != RequestKind.PORT || it.port != null) } ?:
            (question?.question == true && !question.fromHuman && simple(ask) &&
                (question.context.isEmpty() || simple(question.context)) &&
                question.options.all(::simple) && item.conversation?.earlier == 0)
    }

    fun choices(scale: Float) = question?.options.orEmpty().takeIf { options ->
        options.size in 1..2 && options.all { it.isNotBlank() && it.all { c -> c.code in 32..126 } &&
            (it.length + 7) * scale <= if (options.size == 2) 11 else 17 }
    }.orEmpty()
}

internal data class VisibleWait(val key: String, val changed: Long?, val parent: String?)

internal fun Overview.visibleWait(page: Any): VisibleWait? {
    val item = when (page) {
        is ThreadPage -> host(page.entry, page.instance)?.waiting?.find {
            it.goblin.id.remote == page.goblin && it.conversation?.id?.remote == page.thread
        }
        is Review -> host(page.entry, page.instance)?.waiting?.find {
            it.goblin.id.remote == page.goblin && it.request?.id?.remote == page.request &&
                it.request?.approval == page.approval
        }
        else -> null
    } ?: return null
    return VisibleWait(item.waitKey, item.conversation?.changedAt, item.conversation?.latest?.id?.remote)
}

// Compare the displayed question and decision context, never read receipts,
// activity, or other changes to the session that don't affect the decision.
internal data class ShadeEvidence(
    val context: RequestContext,
    val request: HostRequest?,
    val conversation: ItemId?,
    val changed: Long?,
    val question: Message?,
    val earlier: Int?,
)

internal fun WaitingItem.evidence(): ShadeEvidence {
    val g = goblin
    return ShadeEvidence(request?.context(g) ?: RequestContext(g.id, g.agentName, g.phase,
        g.project, g.branch, g.raid?.id, g.raid?.name, null), request,
        conversation?.id, conversation?.changedAt,
        conversation?.latest?.copy(read = false, unread = false), conversation?.earlier)
}

internal fun ShadeItem.sameDisplay(other: ShadeItem) =
    instance == other.instance && stretch == other.stretch && host == other.host &&
        status == other.status && sending == other.sending && item.evidence() == other.item.evidence()

// Keep only the newest silent update per tag. Never recreate a row that has
// disappeared from the shade, even if a delivery check was already scheduled.
internal class NotificationCorrections<T> {
    private data class Update<T>(val version: String, val value: T, val attempts: Int = 0)
    private val pending = linkedMapOf<String, Update<T>>()

    fun track(tag: String, version: String, value: T) {
        pending[tag] = Update(version, value)
    }

    fun cancel(tag: String) { pending.remove(tag) }

    fun next(visible: Map<String?, String?>): Pair<String, T>? {
        pending.entries.removeAll { (tag, expected) -> tag !in visible || visible[tag] == expected.version }
        val (tag, update) = pending.entries.firstOrNull() ?: return null
        pending.remove(tag)
        if (update.attempts < 2) pending[tag] = update.copy(attempts = update.attempts + 1)
        return tag to update.value
    }
}
