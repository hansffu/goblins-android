package io.github.hansffu.goblins.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ServerEntry(
    val id: String,
    val label: String,
    val user: String,
    val fingerprint: String = "",
    val keyAlias: String? = null,
    val algorithm: String? = null,
    val embedded: Boolean = false,
) {
    val account get() = "$user@$label"
    val valid get() = label.length in 1..253 && label.matches(Regex("[a-zA-Z0-9._:-]+")) &&
        label.any { it.isLetterOrDigit() } && user.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}"))
}

fun Iterable<ServerEntry>.duplicate(candidate: ServerEntry) = firstOrNull {
    it.id != candidate.id && (it.label.trimEnd('.').equals(candidate.label.trimEnd('.'), true) ||
        candidate.fingerprint.isNotEmpty() && it.fingerprint == candidate.fingerprint)
}

data class Contact(val time: Long, val goblins: Int, val waiting: Int?)
class ConnectionFailure(val state: Connection) : java.io.IOException()
data class ItemId(val entry: String, val remote: String)
enum class SessionPhase { STARTING, RUNNING, STOPPING, STOPPED, FAILED }
enum class Activity { WORKING, WAITING, IDLE, UNKNOWN }
data class Raid(val id: ItemId, val name: String, val paused: Boolean, val memberCount: Int? = null)
data class Goblin(
    val id: ItemId,
    val agentName: String,
    val configuration: String,
    val activity: Activity?,
    val project: ItemId?,
    val raid: Raid?,
    val role: String?,
    val owner: Boolean,
    val branch: String? = null,
    val hasCheckout: Boolean = false,
    val phase: SessionPhase = SessionPhase.RUNNING,
    val scope: String? = null,
    val createdBy: ItemId? = null,
    val creatorName: String? = null,
    val launch: Configuration? = null,
    val terminalAttached: Boolean = false,
    val terminals: List<io.github.hansffu.goblins.protocol.SessionTerminal> = emptyList(),
    val exitCode: Int? = null,
    val acp: Boolean = false,
)
// Only context shown in Review or needed to identify the operation belongs here.
// Activity, Raid size and other incidental session updates must not reset a gesture.
data class RequestContext(
    val goblin: ItemId, val name: String, val phase: SessionPhase, val project: ItemId?,
    val branch: String?, val raid: ItemId?, val raidName: String?, val dockerScope: String?,
)

fun HostRequest.context(g: Goblin) = RequestContext(g.id, g.agentName, g.phase, g.project,
    g.branch, g.raid?.id, g.raid?.name, g.scope.takeIf { kind == RequestKind.DOCKER })

data class PortPreview(val source: String, val destination: Int)
data class CommandPreview(val directory: String, val timeout: String, val environment: List<String>)
data class CommandResult(val exit: Int?, val signal: Int?)

data class HostRequest(val id: ItemId, val goblin: ItemId, val state: String, val kind: RequestKind,
    val detail: String = "", val createdAt: Long = 0, val approval: String = "",
    val approved: Boolean? = null, val decidedAt: Long? = null,
    val reason: String = "", val command: CommandPreview? = null, val extra: String = "",
    val previewIdentity: String? = null, val port: PortPreview? = null,
) {
    val decidable get() = state == "pending" && approved == null && approval.isNotBlank() &&
        id.remote.isNotBlank() && goblin.remote.isNotBlank() && kind != RequestKind.RAID_OWNER &&
        detail.isNotBlank() && (kind != RequestKind.HOST_COMMAND || command != null)
    val quick get() = decidable && kind in setOf(RequestKind.PACKAGE, RequestKind.PORT) &&
        detail.all { it.code in 33..126 || (kind == RequestKind.PORT && it in " →") }
}
enum class RequestKind { PACKAGE, DOCKER, DEV_SHELL, HOST_COMMAND, PORT, RAID_OWNER }
data class Message(val id: ItemId, val body: String, val fromHuman: Boolean,
    val createdAt: Long = 0, val question: Boolean = false, val options: List<String> = emptyList(),
    val unread: Boolean = false, val parent: String? = null, val blocking: Boolean = false,
    val recommendation: String? = null, val context: String = "", val read: Boolean = false,
    val direct: Boolean = false,
)
data class Conversation(val id: ItemId, val goblin: ItemId, val status: String, val messages: List<Message>, val subject: String, val unread: Boolean = false,
    val changedAt: Long = 0, val completeTail: Boolean = true,
) {
    val latest get() = messages.lastOrNull().takeIf { completeTail }
    /** The latest message that went through the inbox. Direct messages go to the agent's chat instead. */
    val latestInbox get() = messages.lastOrNull { !it.direct }.takeIf { completeTail }
    val answered get() = status == "blocking" && latestInbox?.let { it.fromHuman && it.createdAt >= changedAt } == true
    val earlier get() = messages.filter { !it.direct }.asReversed().drop(1).takeWhile { !it.fromHuman }.count { it.question }
}

enum class Incompatibility { HANDSHAKE, SUBSCRIPTION, INVALID_SNAPSHOT, FRAME_LIMIT, INVALID_RESULT }

enum class MailboxFreshness { LOADING, STALE, CURRENT }

sealed interface Connection {
    data class Connecting(val slow: Boolean = false) : Connection
    data object Offline : Connection
    data class Verify(val fingerprint: String, val algorithm: String) : Connection
    data object KeyChanged : Connection
    data object SignInFailed : Connection
    data object NoServer : Connection
    data class Incompatible(val reason: Incompatibility, val api: UInt? = null) : Connection
    data class Live(
        val instance: String,
        val goblins: List<Goblin>,
        val requests: List<HostRequest>,
        val conversations: List<Conversation>,
        val mailbox: MailboxFreshness,
        val inactive: List<Goblin> = emptyList(),
        val rosters: List<Roster> = emptyList(),
        val history: RaidHistory? = null,
        val connectionId: Long = 0,
    ) : Connection
}

/** Use a fresh globally unique operation key across all Clients acting as Host. */
data class Send(val operation: ItemId, val goblin: ItemId, val body: String,
    val target: String? = null, val parent: String? = null, val decision: Boolean? = null,
    val approval: String? = null, val instance: String? = null,
    /** Typed into the agent's own chat. A retry must repeat every parameter, so keep them all. */
    val direct: Boolean = false, val subject: String? = null, val resolved: Boolean = false,
) {
    init { require(operation.entry == goblin.entry) }
}

sealed interface Outcome {
    data object Unconfirmed : Outcome
    /** Local refusal only. The earlier operation retains its own outcome. */
    data object DuplicateKey : Outcome
    data object Rejected : Outcome
    data class Accepted(val message: ItemId) : Outcome
}

fun interface ServerStore {
    fun entries(): List<ServerEntry>
}

class DuplicateOperation : IllegalArgumentException("Operation key already used")

interface ActionStore {
    val outstanding: StateFlow<Map<ItemId, Send>>
    fun hasUsed(operation: ItemId): Boolean
    /** Atomically reserve the key or throw DuplicateOperation without changing evidence. */
    fun record(send: Send)
    fun resolve(send: Send)
}

class MemoryActions : ActionStore {
    private val pending = MutableStateFlow(emptyMap<ItemId, Send>())
    override val outstanding = pending.asStateFlow()
    private val used = mutableSetOf<ItemId>()

    @Synchronized override fun hasUsed(operation: ItemId) = operation in used

    @Synchronized override fun record(send: Send) {
        if (!used.add(send.operation)) throw DuplicateOperation()
        pending.value += send.operation to send
    }

    @Synchronized override fun resolve(send: Send) {
        check(pending.value[send.operation] == send)
        pending.value -= send.operation
    }
}
