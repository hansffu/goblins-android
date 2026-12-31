package io.github.hansffu.goblins.fake

import io.github.hansffu.goblins.protocol.*
import java.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*

/** A Host with a retained mailbox shared by every connection. */
class FakeServer(private val clock: () -> ULong = { 1uL }) {
    private val peers = mutableSetOf<Peer>()
    private var instance = 1
    private var session = "s1"
    private var revision = 0
    private val messages = mutableListOf<MailboxMessage>()
    private val threads = mutableMapOf<String, ThreadRecord>()
    private val receipts = mutableMapOf<String, Pair<JsonObject, MailboxMessage>>()
    private val pendingDirect = mutableMapOf<String, JsonObject>()
    var subscriptions = 0
        private set
    var starts = 0
        private set
    var supportsConfigurations = true
    @Volatile var configurationError: Int? = null
    @Volatile var configurations = ConfigurationsListResult("/manifest/current.json", listOf(
        ConfigurationTarget("bash", "Interactive shell", false, null, emptyList(), emptyMap()),
        ConfigurationTarget("codex", "Coding agent", true, null, emptyList(), mapOf(
            "effort" to TargetOption("Reasoning effort", mapOf(
                "medium" to TargetChoice(null), "high" to TargetChoice("More time to reason"))))),
        ConfigurationTarget("reviewer", "Code review", false, null, emptyList(), emptyMap()),
    ))
    var discoveries = 0
        private set
    var lastLaunch: HostLaunchParams? = null
        private set
    var dropStartReply = false
    var stopOnStart = false
    var omitLaunchRaid = false
    var concurrentRaidOwner: String? = null
    var refuseRole = false
    var sends = 0
        private set
    val messageCount get() = messages.size
    var dropNextReply = false
    var oversized = false
    var api = 1
    var invalidList = false
    var invalidSnapshot = false
    var listError: Int? = null
    var disconnectOnList = false
    var stuckCursor = false
    var sendError: Int? = null
    /** The agent refuses the next direct message with this reason. Nothing is recorded. */
    var directRefusal: String? = null
    /** The next direct message is taken without a confirmation; a retry with its key records it. */
    var directUnconfirmed = false
    var directSends = 0
    var connections = 0
        private set
    var lists = 0
        private set
    @Volatile var delayNext: String? = null
    @Volatile var holdStopping = false
    @Volatile var refuseStop = false
    @Volatile var refuseResize = false
    @Volatile var terminalAttachments = 0
        private set
    @Volatile var resizeRequests = 0
        private set
    @Volatile var refusedResizes = 0
        private set
    @Volatile var holdSendNotification = false

    @Synchronized fun releaseSendNotification() {
        holdSendNotification = false
        notifyPeers()
    }

    private val nextTerminal = mutableMapOf<String, Int>()
    private val recent = mutableMapOf<Pair<String, String>, String>()
    private val consumers = mutableMapOf<Pair<String, String>, () -> Unit>()
    @Volatile var sharedDetaches = 0
        private set
    @Volatile var sharedCreates = 0
        private set

    @Synchronized fun shared(session: String) = overview?.sessions?.singleOrNull { it.id == session }?.terminals.orEmpty()

    private fun updateShared(session: String, rows: List<SessionTerminal>) {
        val data = checkNotNull(overview)
        overview = data.copy(sessions = data.sessions.map { if (it.id == session) it.copy(terminals = rows) else it })
        notifyPeers()
    }

    @Synchronized fun addShared(session: String, name: String? = null, agent: Boolean = false,
                                preview: String = "$ ", attached: Boolean = false): SessionTerminal {
        val number = nextTerminal.getOrDefault(session, 0) + 1
        nextTerminal[session] = number
        val row = SessionTerminal("t$number", name, name ?: "shell",
            if (agent) SessionTerminalOrigin.AGENT else SessionTerminalOrigin.HOST, clock(), 24u, 80u, attached)
        recent[session to row.id] = preview
        updateShared(session, shared(session) + row)
        return row
    }

    @Synchronized fun setRecent(session: String, id: String, text: String) {
        recent.replace(session to id, text)
    }

    @Synchronized fun attachShared(session: String, id: String, eof: () -> Unit): () -> Unit {
        val row = shared(session).single { it.id == id }
        check(!row.attached)
        consumers[session to id] = eof
        updateShared(session, shared(session).map { if (it == row) it.copy(attached = true) else it })
        return {
            synchronized(this) {
                // A late channel close must never disconnect a newer consumer.
                if (consumers[session to id] === eof) releaseShared(session, id)
            }
        }
    }

    private fun releaseShared(session: String, id: String) {
        consumers.remove(session to id)?.invoke()
        updateShared(session, shared(session).map { if (it.id == id) it.copy(attached = false) else it })
    }

    @Synchronized fun endShared(session: String, id: String) {
        recent.remove(session to id)
        updateShared(session, shared(session).filterNot { it.id == id })
        consumers.remove(session to id)?.invoke()
    }

    @Synchronized fun setTerminalAttached(sessionId: String, attached: Boolean) {
        val data = checkNotNull(overview)
        val target = data.sessions.single { it.id == sessionId }
        check(!attached || (!target.terminalAttached && target.state == SessionState.RUNNING))
        if (attached) terminalAttachments++
        overview = data.copy(sessions = data.sessions.map {
            if (it == target) it.copy(terminalAttached = attached) else it
        })
        notifyPeers()
    }

    // Simulate stdout EOF arriving before state.changed reaches the subscriber.
    @Synchronized fun endTerminalBeforeNotification(sessionId: String, state: SessionState, exit: Int?) {
        val data = checkNotNull(overview)
        overview = data.copy(sessions = data.sessions.map {
            if (it.id != sessionId) it else it.copy(state = state, exitCode = exit,
                terminalAttached = false, terminalDetached = state == SessionState.RUNNING)
        })
    }

    @Synchronized fun refreshActivity(sessionId: String) {
        val data = checkNotNull(overview)
        overview = data.copy(sessions = data.sessions.map {
            if (it.id == sessionId) it.copy(agentState = AgentState.WORKING,
                integration = it.integration ?: "mock") else it
        })
        notifyPeers()
    }

    @Synchronized fun starting(sessionId: String) {
        val data = checkNotNull(overview)
        overview = data.copy(sessions = data.sessions.map {
            if (it.id == sessionId) it.copy(state = SessionState.STARTING) else it
        })
        notifyPeers()
    }

    private var delayed: (() -> Unit)? = null
    private var overview: StateSnapshot? = null

    private fun snapshot(): String {
        val data = overview ?: return baseSnapshot()
        return Codecs.StateSnapshotCodec.write(data.copy(instance = "i$instance",
            messaging = data.messaging.copy(revision = revision.toULong()))).toString()
    }

    /** Install before connecting. Separate Hosts deliberately reuse IDs and names. */
    fun seedOverview(desktop: Boolean, withHistory: Boolean = false, seededAt: ULong = clock(), chat: Boolean = false) {
        val base = Codecs.StateSnapshotCodec.read(Json.parseToJsonElement(baseSnapshot()))
        val raid = SessionRaid("r1", if (desktop) "release-2-4" else "web-revamp",
            null, if (desktop) "s1" else null, !desktop)
        fun member(n: Int, name: String, role: String?, activity: AgentState, project: String,
                   config: String = "codex") = base.sessions.single().copy(
            id = "s$n", name = config, agentName = name, configuration = "/manifest/$config.json",
            options = if (config == "codex") mapOf("effort" to "medium") else emptyMap(),
            integration = config.takeUnless { it == "bash" }, agentState = activity,
            agentStateSince = 1uL,
            cwd = "/work/$project", raid = role?.let { raid.copy(role = it) },
        )
        val rows = if (desktop) listOf(
            member(1, "lead", "coordinator", AgentState.WORKING, "goblins"),
            member(2, "api-refactor", "backend", AgentState.WAITING_INPUT, "goblins").copy(
                selectedDirectory = WireSelectedDirectory("api", "/trees/goblins/api"),
                grants = listOf(PathGrant("/trees/goblins/api", "/trees/goblins/api", false, PathGrantKind.EXPLICIT))),
            member(3, "test-runner", "qa", AgentState.WORKING, "goblins").copy(
                createdBy = CreatedBy("s1", "lead"), selectedDirectory = WireSelectedDirectory("tests", "/trees/goblins/tests"),
                grants = listOf(PathGrant("/trees/goblins/tests", "/trees/goblins/tests", false, PathGrantKind.EXPLICIT))),
            member(4, "docs-writer", "docs", AgentState.IDLE, "goblins-docs").copy(
                protocol = if (chat) AgentProtocol.ACP else AgentProtocol.TERMINAL),
            member(5, "shell", null, AgentState.UNKNOWN, "scratch", "bash"),
        ) else listOf(
            member(1, "lead", "ui", AgentState.UNKNOWN, "web", "review-bot"),
            member(2, "frontend", "design", AgentState.WAITING_APPROVAL, "web"),
        )
        fun request(n: Int, kind: PermissionRecordKind) = PermissionRecord(kind, "p$n",
            rows[n-1].id, rows[n-1].agentName, "approval-$n", if (desktop) "pandoc" else "", "", "pending", null,
            if (desktop) null else Codecs.HostCommandApprovalPreviewCodec.write(HostCommandApprovalPreview(
                HostCommandApprovalPreviewKind.HOST_COMMAND, "Restart", "restart", "systemctl --user restart web",
                "/work/web", "30s", emptyList())), null, createdAt = seededAt.coerceAtLeast(540000uL) / 1000uL -
                if (desktop) 540uL else 60uL)
        val requests = if (desktop) listOf(request(3, PermissionRecordKind.PACKAGE))
            else listOf(request(2, PermissionRecordKind.HOST_COMMAND))
        val history = if (withHistory) listOf(request(3, PermissionRecordKind.PACKAGE).copy(
            id = "previous", approval = "previous-approval", `package` = "graphviz", approved = false, state = "denied"
        )) else emptyList()
        overview = base.copy(sessions = rows, permissions = requests + history,
            raids = listOf(RaidRecord(raid.id, raid.name, raid.owner, null, raid.paused, 1uL, rows.members())))
        fun thread(n: Int, subject: String, waiting: Boolean = true) {
            val row = rows[n-1]
            val seq = (messages.size + 1).toULong()
            val age = when (n) { 2 -> 12; 4 -> 4; else -> 3 }.toULong() * 60000uL
            val now = seededAt.coerceAtLeast(age) - age
            val message = MailboxMessage("m$seq", "c$seq", row.id, "host", row.agentName, "Host",
                null, when (n) {
                    2 -> "Which database should the integration tests run against?"
                    4 -> "Keep the old CLI flags in the guide, or document only the new ones?"
                    else -> "Please review the latest changes."
                }, seq, now, MailboxState.QUEUED, 0uL, null,
                type = Field.Present(if (waiting) MessageType.QUESTION else MessageType.TEXT),
                question = if (waiting) Field.Present(MessageQuestion("", when (n) {
                    2 -> listOf("SQLite in-memory", "Postgres via Docker")
                    4 -> listOf("New only", "Both, mark deprecated")
                    else -> emptyList()
                }, if (n == 2) Field.Present("SQLite in-memory") else Field.Missing)) else Field.Missing,
                kind = Field.Present(ThreadKind.HOST))
            messages.add(message)
            threads[message.conversation] = ThreadRecord(message.conversation, ThreadKind.HOST, row.id,
                subject, row.id, now, seq, now, if (waiting) ThreadStatus.BLOCKING else ThreadStatus.OPEN,
                row.id, now, message.id, 1uL)
            revision++
        }
        if (desktop) {
            seedActivity(seededAt)
            thread(2, "Pool swap + integration tests")
            thread(4, "Keep the old settings?")
            thread(1, "Release checklist", false)
            thread(3, "Review test fixtures", false)
        } else {
            thread(1, "Navigation review")
            thread(2, "Typography", false)
        }
    }

    private fun List<HostSession>.members() = filter { it.raid != null }.map {
        RaidMemberRecord(it.id, it.agentName, it.name, it.raid?.role, "running", it.agentState,
            null, it.raid?.owner == it.id, if (it.id == "s3") "s1" else null, it.options)
    }

    private val events = mutableListOf<CommunicationsEvent>()
    val historyCursors = mutableListOf<ULong>()
    var invalidHistory = false
    var raidWrites = 0
        private set

    private fun event(kind: String, data: JsonObject, actor: String = "host") {
        events += CommunicationsEvent("i$instance", (events.lastOrNull()?.sequence ?: 0uL) + 1uL, clock(), kind, actor, emptyList(), data)
    }

    private fun joined(raid: String, session: String) = event("raid.joined", buildJsonObject {
        put("raid", raid); put("session", session); put("created_by", JsonNull); put("role", JsonNull)
    })

    private fun seedActivity(now: ULong) {
        event("raid.created", buildJsonObject {
            put("raid", "r1"); put("name", "release-2-4"); put("owner", "s1")
        }, "s1")
        joined("r1", "s4")
        fun message(n: Int, from: String, to: String, body: String, parent: String? = null) {
            val rows = checkNotNull(overview).sessions
            val record = MailboxMessage("a$n", "ac", from, to, rows.first { it.id == from }.agentName,
                rows.first { it.id == to }.agentName, parent, body, n.toULong(),
                now.coerceAtLeast(600000uL) - (10 - n).toULong() * 60000uL, MailboxState.QUEUED,
                0uL, null, kind = Field.Present(ThreadKind.GOBLIN))
            event(if (parent == null) "message.accepted" else "message.replied", buildJsonObject {
                put("key", "activity-$n")
                put("method", if (parent == null) "messages.send" else "messages.reply")
                putJsonObject("change") {
                    put("message", Codecs.MailboxMessageCodec.write(record))
                    if (parent == null) { put("raid", "r1"); put("route", "raid") } else put("completed", parent)
                }
            }, from)
        }
        message(1, "s1", "s4", "Please check the **release notes**.")
        message(2, "s2", "s3", "Pool migrated on feat/pg-pool. Please run the suite.")
        message(3, "s3", "s2", "Tests are running. I’ll send the results here.", "a2")
    }

    /** Retained events from unrelated routes plus a second reply in the same chain. */
    @Synchronized fun historyEdges() {
        val prior = events.last().data.jsonObject["change"]!!.jsonObject
        val original = Codecs.MailboxMessageCodec.read(prior.getValue("message"))
        fun add(id: String, route: String?, raid: String?, parent: String?) {
            val message = original.copy(id = id, sender = original.recipient, recipient = original.sender,
                senderName = original.recipientName, recipientName = original.senderName,
                inReplyTo = parent, raidName = Field.Present("release-2-4"))
            event(if (parent == null) "message.accepted" else "message.replied", buildJsonObject {
                putJsonObject("change") {
                    put("message", Codecs.MailboxMessageCodec.write(message))
                    if (parent != null) put("completed", parent)
                    else { put("route", route); put("raid", raid) }
                }
            }, message.sender)
        }
        add("chain", null, null, "a3")
        add("orphan", null, null, "absent")
        add("other-raid", "raid", "old-r1", null)
        add("host", "host", null, null)
        revision++
        notifyPeers()
    }

    @Synchronized fun historyTraffic(count: Int) {
        repeat(count) { event("operation.completed", buildJsonObject {}) }
        revision++
        notifyPeers()
    }

    @Synchronized fun trimHistory(count: Int) {
        repeat(count) { events.removeAt(0) }
        revision++
        notifyPeers()
    }

    @Synchronized fun changeDesktopForRaid() {
        val raid = checkNotNull(overview).raids.first()
        val data = checkNotNull(overview)
        val former = data.sessions.single { it.id == "s3" }
        val replacement = former.copy(id = "s9", createdBy = null)
        overview = data.copy(sessions = data.sessions.filterNot { it.id == "s3" } + replacement)
        updateRaid(raid, raid.members.filterNot { it.id == "s3" } + listOf(replacement).members())
        notifyPeers()
    }

    @Synchronized fun raidCandidates() {
        val data = checkNotNull(overview)
        val free = data.sessions.last()
        val busy = free.copy(id = "s7", agentName = "frontend",
            raid = SessionRaid("r2", "web-revamp", "ui", "s7", false))
        val extra = free.copy(id = "s8", agentName = "release-integration-verification")
        overview = data.copy(sessions = data.sessions + busy + extra,
            raids = data.raids + RaidRecord("r2", "web-revamp", "s7", null, false, 1uL, listOf(busy).members()))
        notifyPeers()
    }

    private fun updateRaid(old: RaidRecord, members: List<RaidMemberRecord>, owner: String? = old.owner,
        stopped: Set<String> = emptySet()): RaidRecord {
        val data = checkNotNull(overview)
        val next = old.copy(owner = owner, paused = owner == null,
            formerOwner = if (owner == null) old.owner ?: old.formerOwner else null,
            generation = if (owner == old.owner) old.generation else old.generation + 1uL, members = members.map { it.copy(owner = it.id == owner) })
        val rows = data.sessions.map { row ->
            val current = members.find { it.id == row.id }
            val membership = when {
                current != null -> SessionRaid(old.id, old.name, current.role, owner, next.paused)
                row.raid?.id == old.id -> null
                else -> row.raid
            }
            row.copy(raid = membership, state = if (row.id in stopped) SessionState.STOPPED else row.state)
        }
        overview = data.copy(sessions = rows, raids = data.raids.mapNotNull {
            if (it.id == old.id) next.takeIf { members.isNotEmpty() } else it
        })
        return next
    }

    private fun raidRpc(method: String, params: JsonObject): JsonElement? {
        val data = overview ?: return null
        val raid = data.raids.singleOrNull { it.name == params.text("raid") } ?: return null
        if (method == "raids.members") return Codecs.RaidRecordCodec.write(raid)
        if ("id" in params && params.text("id") != raid.id ||
            "generation" in params && params.text("generation").toULong() != raid.generation) return null
        val members = raid.members
        val target = members.singleOrNull { it.id == params["session"]?.jsonPrimitive?.content }
        raidWrites++
        val result = when (method) {
            "raids.invite" -> {
                val ids = Codecs.RaidInviteParamsCodec.read(params).sessions
                val added = ids.map { id ->
                    val row = data.sessions.singleOrNull { it.id == id && it.raid == null &&
                        it.state == SessionState.RUNNING } ?: return null
                    RaidMemberRecord(id, row.agentName, row.name, null, "running", row.agentState,
                        null, false, null, row.options)
                }
                ids.forEach { joined(raid.id, it) }
                updateRaid(raid, members + added)
            }
            "raids.set_role" -> {
                target ?: return null
                updateRaid(raid, members.map { if (it == target) it.copy(role = params.text("role")) else it })
            }
            "raids.set_owner" -> updateRaid(raid, members, target?.id ?: return null)
            "raids.kick" -> {
                target ?: return null
                event("raid.left", buildJsonObject {
                    put("raid", raid.id); put("session", target.id); put("reason", "kicked")
                })
                val next = updateRaid(raid, members - target, raid.owner.takeUnless { it == target.id })
                return Codecs.RaidChangeResultCodec.write(RaidChangeResult(true, next.members.isEmpty(),
                    next.members.isNotEmpty() && next.paused))
            }
            "raids.destroy" -> {
                val stops = if (params.text("stop_members").toBoolean()) members.map { it.id } else emptyList()
                updateRaid(raid, emptyList(), stopped = stops.toSet())
                return Codecs.RaidDestroyResultCodec.write(RaidDestroyResult(true, stops))
            }
            else -> return null
        }
        return Codecs.RaidRecordCodec.write(result)
    }

    fun seedEmpty() {
        overview = Codecs.StateSnapshotCodec.read(Json.parseToJsonElement(baseSnapshot()))
            .copy(sessions = emptyList())
    }

    /** A second Client stops the writer, moves QA out and starts a new Member. */
    @Synchronized fun changeDesktop() {
        val before = checkNotNull(overview)
        val raid = before.raids.single()
        val rows = before.sessions.map {
            when (it.id) {
                "s1" -> it.copy(agentState = AgentState.IDLE)
                "s3" -> it.copy(raid = null)
                "s4" -> it.copy(state = SessionState.STOPPED, raid = null)
                else -> it
            }
        } + before.sessions[1].copy(id = "s6", agentName = "newcomer", agentState = AgentState.WORKING)
        overview = before.copy(sessions = rows, raids = listOf(raid.copy(members = rows.members())))
        notifyPeers()
    }

    @Synchronized fun setBlocking(conversation: String, blocking: Boolean) {
        val thread = threads.getValue(conversation)
        threads[conversation] = thread.copy(status = if (blocking) ThreadStatus.BLOCKING else ThreadStatus.OPEN,
            statusChangedAt = clock(), statusChangedBy = thread.session)
        revision++
        notifyPeers()
    }

    var decisions = 0
        private set
    @Volatile var decisionError: Int? = null
    private var exitCode: Int? = null

    fun seedRequests(command: String = "systemctl --user restart web", directory: String = "/work/web") {
        seedOverview(false)
        val data = checkNotNull(overview)
        val source = data.permissions.single()
        fun row(id: String, kind: PermissionRecordKind, preview: JsonElement?, reason: String) =
            source.copy(id = id, approval = "approval-$id", kind = kind, preview = preview, reason = reason)
        overview = data.copy(permissions = listOf(
            source.copy(reason = "The proxy still has the old certificate. Restarting it lets the web app reach the API.",
                preview = Codecs.HostCommandApprovalPreviewCodec.write(
                    Codecs.HostCommandApprovalPreviewCodec.read(checkNotNull(source.preview)).copy(command = command, directory = directory))),
            row("package", PermissionRecordKind.PACKAGE, null, "Build the project guide.").copy(`package` = "pandoc"),
            row("port", PermissionRecordKind.PORT, Codecs.PortApprovalPreviewCodec.write(
                PortApprovalPreview("Web preview", "5173", "127.0.0.1", 5173u, 5173u)), "Preview the web app."),
            row("docker", PermissionRecordKind.DOCKER, Codecs.DockerApprovalPreviewCodec.write(
                DockerApprovalPreview("Use the Scope’s Docker engine")), "Run integration tests."),
            row("shell", PermissionRecordKind.DEVSHELL, Json.parseToJsonElement(
                """{"kind":"devshell","reference":"web","from":1,"to":2,"attention":[],"files":[],
                    "inputs":[],"packages":[],"env":[],"fetch":0,"build":0,"download":null,"incoming":[],"diff":""}"""
            ), "Refresh the project tools.")
        ))
    }

    @Synchronized fun changeRequest(id: String, state: String = "pending", approved: Boolean? = null,
        replace: Boolean = false, exit: Int? = null, remove: Boolean = false, reason: String? = null) {
        val data = checkNotNull(overview)
        exitCode = exit
        overview = data.copy(permissions = data.permissions.mapNotNull {
            when {
                it.id != id -> it
                remove -> null
                replace -> it.copy(approval = it.approval + "-new", reason = "Updated request.")
                else -> it.copy(state = state, approved = approved, reason = reason ?: it.reason)
            }
        })
        notifyPeers()
    }

    @Synchronized fun malformedPreviews() {
        val state = checkNotNull(overview)
        val original = state.permissions.single { it.kind == PermissionRecordKind.HOST_COMMAND }
        overview = state.copy(permissions = listOf(original.copy(preview = JsonObject(emptyMap())),
            original.copy(id = "port", kind = PermissionRecordKind.PORT, preview = JsonPrimitive("invalid"))))
        notifyPeers()
    }

    @Synchronized fun goblinRead(id: String) {
        val index = messages.indexOfFirst { it.id == id && it.sender == "host" }
        messages[index] = messages[index].copy(readAt = Field.Present(clock()))
        revision++
        notifyPeers()
    }

    @Synchronized fun askAgain(conversation: String = "c1") {
        val thread = threads.getValue(conversation)
        val previous = messages.last { it.conversation == conversation && it.sender == thread.session }
        val seq = (messages.size + 1).toULong()
        val next = previous.copy(id = "m$seq", createdSequence = seq, createdAt = clock(),
            body = "Should I also test the migration?", readAt = Field.Missing,
            question = Field.Present(MessageQuestion("Migration", listOf("Yes", "No"))))
        messages.add(next)
        threads[conversation] = thread.copy(lastMessage = next.id, updatedAt = next.createdAt, unread = thread.unread + 1uL,
            status = if (thread.status == ThreadStatus.RESOLVED) ThreadStatus.OPEN else thread.status,
            statusChangedAt = if (thread.status == ThreadStatus.RESOLVED) next.createdAt else thread.statusChangedAt)
        revision++
        notifyPeers()
    }

    @Synchronized fun releaseReply() {
        val reply = checkNotNull(delayed)
        delayed = null
        reply()
    }

    @Synchronized fun burst(count: Int) {
        repeat(count) {
            revision++
            notifyPeers()
        }
    }

    @Synchronized fun connect(): RpcStream = Peer().also { connections++; peers.add(it) }
    @Synchronized fun disconnect() = peers.toList().forEach { it.close() }
    @Synchronized fun restart(clearMailbox: Boolean = false) {
        disconnect()
        instance++
        consumers.values.forEach { it() }
        consumers.clear()
        recent.clear()
        nextTerminal.clear()
        overview = overview?.let { data ->
            data.copy(sessions = data.sessions.map { it.copy(terminals = emptyList(), terminalAttached = false) })
        }
        if (clearMailbox) {
            threads.clear()
            messages.clear()
            receipts.clear()
        }
    }
    @Synchronized fun replaceGoblin() {
        session = "s2"
        notifyPeers()
    }
    @Synchronized fun evictReceipts() = receipts.clear()

    private fun notifyPeers() {
        peers.filter { it.subscribed }.forEach { it.changed() }
    }

    // Independent raw fixtures exercise the actual field names and envelope.
    private fun baseSnapshot(): String {
        if (invalidSnapshot) return "{}"
        val padding = if (oversized) "x".repeat(1048576) else ""
        return """{"instance":"i$instance","sessions":[{
            "id":"$session","agent_name":"lead","name":"default","description":"$padding",
            "configuration":"default","integration":null,"terminal":"","attach":"",
            "docker_enabled":false,"pty_eof":false,"terminal_complete":false,"terminal_interrupted":false,
            "terminal_attached":false,"terminal_detached":false,"scope":null,"dev_shell":null,
            "cwd":null,"created_by":null,"agent_state":"idle","agent_state_since":null,
            "activity_problem":null,"inbox":0,"state":"running","identity":null,"initial_packages":[],
            "packages":[],"auto_approve":[],"server_log":null,"stop_reason":null,"detail":null,
            "recreated_from":null,"exit_code":null,"raid":null,"shells":0,"execs":0,"terminals":[],
            "skipped":[],"selected_directory":null,"grants":[],"options":{},"ports":[]
        }],"permissions":[],"raids":[],"scopes":[],
        "messaging":{"revision":$revision,"audit_failed":false,"raid_audit_failed":false}}"""
    }

    private inner class Peer : RpcStream {
        private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        private var buffer = byteArrayOf()
        private var position = 0
        private var sequence = 0
        var subscribed = false
        private var initialized = false

        override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position == this.buffer.size) {
                this.buffer = incoming.receiveCatching().getOrNull() ?: return -1
                position = 0
            }
            val count = minOf(length, this.buffer.size - position)
            this.buffer.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }

        override fun close() {
            synchronized(this@FakeServer) {
                peers.remove(this)
                incoming.close()
            }
        }

        private fun emit(json: String) {
            val bytes = json.encodeToByteArray()
            incoming.trySend("Content-Length: ${bytes.size}\r\n\r\n".encodeToByteArray() + bytes).getOrThrow()
        }

        private fun state() = """{"subscription":"sub","sequence":$sequence,"snapshot":${snapshot()}}"""
        fun changed() {
            sequence++
            emit("""{"jsonrpc":"2.0","method":"state.changed","params":${state()}}""")
        }

        override suspend fun write(bytes: ByteArray) {
            val (header, body) = bytes.decodeToString().split("\r\n\r\n", limit = 2)
            require(header == "Content-Length: ${body.encodeToByteArray().size}")
            synchronized(this@FakeServer) {
                if (this !in peers) throw IOException("Disconnected")
                dispatch(Json.parseToJsonElement(body).jsonObject)
            }
        }

        private fun dispatch(request: JsonObject) {
            val id = request.getValue("id")
            val params = request.getValue("params").jsonObject
            val method = request.getValue("method").jsonPrimitive.content
            fun reject(code: Int = -32602, message: String = "Rejected") = emit(
                """{"jsonrpc":"2.0","id":$id,"error":{"code":$code,"message":${JsonPrimitive(message)}}}"""
            )
            if (!initialized && method != "initialize") return reject()
            val result = when (method) {
                "configurations.list" -> {
                    discoveries++
                    if (!supportsConfigurations) return reject(Errors.MethodNotFound)
                    configurationError?.let { return reject(it) }
                    if (params.isNotEmpty()) return reject()
                    Codecs.ConfigurationsListResultCodec.write(configurations)
                }
                "history.list" -> {
                    val records = overview?.sessions.orEmpty().mapIndexed { index, row ->
                        val time = (index + 1).toULong()
                        HistoryRecord(4u, row.id, row.configuration, row.agentName, row.cwd, null, null, false,
                            HistoryPackages(emptyList(), emptyList(), emptyList()), emptyMap(), listOf(row.id),
                            emptyList(), row.selectedDirectory, time, time, null, true, row.grants)
                    }
                    Codecs.HistoryListResultCodec.write(HistoryListResult("/history", records, false))
                }
                "sessions.start" -> {
                    val data = overview ?: return reject()
                    val launch = Codecs.HostLaunchParamsCodec.read(params)
                    val name = (launch.name as? Field.Present)?.value ?: return reject()
                    val path = (launch.cwd as? Field.Present)?.value ?: return reject()
                    val selected = (launch.raid as? Field.Present)?.value?.takeUnless { omitLaunchRaid }
                    val existing = data.raids.singleOrNull { it.name == selected }
                    if (existing?.paused == true) return reject()
                    val raid = existing ?: selected?.let {
                        RaidRecord("new${starts + 1}", it, concurrentRaidOwner ?: "run${starts + 1}",
                            null, false, 0uL, emptyList())
                    }
                    if (launch.configuration == "/missing") return reject()
                    lastLaunch = launch
                    val n = ++starts
                    val base = Codecs.StateSnapshotCodec.read(Json.parseToJsonElement(baseSnapshot())).sessions.single()
                    val row = base.copy(state = if (stopOnStart) SessionState.STOPPED else SessionState.RUNNING,
                        id = "run$n", agentName = "helper-$n", name = name, configuration = launch.configuration,
                        cwd = path, options = (launch.options as? Field.Present)?.value.orEmpty(),
                        raid = raid?.let { SessionRaid(it.id, it.name, null, it.owner, false) })
                    overview = data.copy(sessions = data.sessions + row, raids = (data.raids + listOfNotNull(raid?.takeIf { existing == null })).map {
                        if (it == raid) it.copy(members = it.members + listOf(row).members()) else it
                    })
                    notifyPeers()
                    if (dropStartReply) return close()
                    Codecs.HostLaunchResultCodec.write(HostLaunchResult(row.id, row.agentName, LaunchState.STARTING, "", ""))
                }
                "initialize" -> {
                    require(params.toString() == """{"api":1}""")
                    initialized = true
                    val feature = if (supportsConfigurations) ",\"configurations-list\"" else ""
                    """{"api":$api,"instance":"i$instance","role":"host","configuration":null,
                    "features":["state-subscribe"$feature],"limits":{"header":256,"body":65536,"frame_seconds":3,
                    "depth":32,"response_body":2097152,"calls":0,"connections":32,"sessions":64,
                    "output_queue":4194304,"snapshot":1900000,"terminal_buffer":65536}}"""
                }
                "state.subscribe" -> {
                    subscriptions++
                    subscribed = true
                    state()
                }
                "communications.list" -> {
                    historyCursors.add(params.after())
                    if (invalidHistory) return emit("""{"jsonrpc":"2.0","id":$id,"result":{"events":[{}]}}""")
                    val page = events.filter { it.sequence > params.after() }.take(2)
                    Codecs.CommunicationsPageResultCodec.write(CommunicationsPageResult(page,
                        page.lastOrNull()?.sequence ?: params.after(), null, events.lastOrNull()?.sequence ?: 0uL,
                        events.firstOrNull()?.sequence ?: 0uL))
                }
                "raids.members", "raids.invite", "raids.destroy", "raids.kick", "raids.set_owner", "raids.set_role" -> {
                    if (method == "raids.set_role" && refuseRole) return reject(-32602)
                    val result = raidRpc(method, params) ?: return reject(if (method == "raids.members") -32004 else -32009)
                    if (method != "raids.members") {
                        notifyPeers()
                        if (dropNextReply) {
                            dropNextReply = false
                            return close()
                        }
                    }
                    result
                }
                "threads.list" -> {
                    lists++
                    if (disconnectOnList) return close()
                    listError?.let { return reject(it) }
                    if (invalidList) return emit("""{"jsonrpc":"2.0","id":$id,"result":{}}""")
                    val page = threads.values.filter { it.createdSequence > params.after() }
                    val cursor = if (stuckCursor) params.after() else page.lastOrNull()?.createdSequence ?: params.after()
                    Codecs.ThreadPageCodec.write(ThreadPage(page, cursor))
                }
                "messages.list" -> {
                    val page = messages.filter { it.conversation == params.text("conversation") && it.createdSequence > params.after() }
                    Codecs.MessagePageCodec.write(MessagePage(page, page.lastOrNull()?.createdSequence ?: params.after()))
                }
                "threads.get" -> Codecs.ThreadRecordCodec.write(threads[params.text("conversation")] ?: return reject())
                "messages.read" -> {
                    val index = messages.indexOfFirst { it.id == params.text("message") && it.recipient == "host" }
                    if (index < 0) return reject()
                    val message = messages[index]
                    if (message.readAt == Field.Missing) {
                        messages[index] = message.copy(readAt = Field.Present(clock()))
                        val thread = threads.getValue(message.conversation)
                        threads[thread.id] = thread.copy(unread = thread.unread - 1uL)
                        revision++
                        notifyPeers()
                    }
                    Codecs.MailboxMessageCodec.write(messages[index])
                }
                "host.status" -> {
                    val job = overview?.permissions?.singleOrNull {
                        it.id == params.text("request") && it.kind == PermissionRecordKind.HOST_COMMAND
                    } ?: return reject(-32004)
                    val exit = exitCode
                    Codecs.HostJobCodec.write(if (exit == null)
                        HostJobActive(job.id, job.state, null, null, "", job.reason, null, "/run/goblins/host-jobs/p2/output.log")
                    else HostJobCompleted(job.id, job.state, null, null, "", job.reason, "", "/run/goblins/host-jobs/p2/output.log", exit, null, exit))
                }
                "permissions.decide" -> {
                    decisions++
                    decisionError?.let { return reject(it) }
                    val change = Codecs.PermissionDecisionParamsCodec.read(params)
                    val snapshot = overview ?: return reject()
                    val target = snapshot.permissions.singleOrNull {
                        it.session == change.session && it.id == change.request && it.approval == change.approval &&
                            it.state == "pending"
                    } ?: return reject(-32009)
                    overview = snapshot.copy(permissions = snapshot.permissions.map {
                        if (it == target) it.copy(approved = change.approved, state = "decided") else it
                    })
                    notifyPeers()
                    if (dropNextReply) {
                        dropNextReply = false
                        return close()
                    }
                    Codecs.PermissionDecisionResultCodec.write(PermissionDecisionResult(true, target.id, change.approved))
                }
                "terminals.list" -> Codecs.TerminalListResultCodec.write(TerminalListResult(shared(params.text("session"))))
                "terminals.create" -> {
                    val create = Codecs.HostTerminalCreateParamsCodec.read(params)
                    if (overview?.sessions?.none { it.id == create.session && it.state == SessionState.RUNNING } != false)
                        return reject()
                    if (shared(create.session).size >= 16) return reject(-32010)
                    sharedCreates++
                    val row = addShared(create.session, (create.name as? Field.Present)?.value)
                    if (dropNextReply) {
                        dropNextReply = false
                        return close()
                    }
                    Codecs.SessionTerminalCodec.write(row)
                }
                "terminals.read" -> {
                    val read = Codecs.HostTerminalReadParamsCodec.read(params)
                    if (read.source != Field.Present(TerminalReadSource.RECENT) || read.lines != Field.Present(2uL))
                        return reject()
                    val text = recent[read.session to read.terminal] ?: return reject()
                    Codecs.TerminalReadResultCodec.write(TerminalReadResult(text, false, 24u, 80u))
                }
                "terminals.close", "terminals.detach", "terminals.resize" -> {
                    val session = params.text("session")
                    val row = shared(session).singleOrNull { it.id == params.text("terminal") } ?: return reject()
                    when (method) {
                        "terminals.close" -> endShared(session, row.id)
                        "terminals.detach" -> {
                            if (!row.attached) return reject(-32009)
                            sharedDetaches++
                            releaseShared(session, row.id)
                        }
                        else -> {
                            resizeRequests++
                            val resize = Codecs.HostTerminalResizeParamsCodec.read(params)
                            if (!row.attached || refuseResize) return reject(-32009)
                            updateShared(session, shared(session).map {
                                if (it == row) it.copy(rows = resize.rows, cols = resize.cols) else it
                            })
                        }
                    }
                    Codecs.ServerStopResultCodec.write(ServerStopResult(true))
                }
                "sessions.get" -> {
                    val row = overview?.sessions?.singleOrNull { it.id == params.text("session") } ?: return reject()
                    Codecs.HostSessionCodec.write(row)
                }
                "sessions.detach" -> {
                    val session = params.text("session")
                    if (overview?.sessions?.none { it.id == session && it.terminalAttached } != false)
                        return reject(-32009)
                    setTerminalAttached(session, false)
                    Codecs.ServerStopResultCodec.write(ServerStopResult(true))
                }
                "sessions.resize" -> {
                    resizeRequests++
                    val change = Codecs.SessionResizeParamsCodec.read(params)
                    if (refuseResize) {
                        refusedResizes++
                        return reject(-32009)
                    }
                    if (overview?.sessions?.none { it.id == change.session && it.terminalAttached } != false)
                        return reject(-32009)
                    Codecs.ServerStopResultCodec.write(ServerStopResult(true))
                }
                "sessions.stop" -> {
                    val data = overview ?: return reject()
                    val target = data.sessions.singleOrNull { it.id == params.text("session") } ?: return reject()
                    if (refuseStop) return reject(-32009)
                    val phase = if (holdStopping) SessionState.STOPPING else SessionState.STOPPED
                    val raid = data.raids.find { it.id == target.raid?.id }
                    if (raid != null && !holdStopping) updateRaid(raid, raid.members.filterNot { it.id == target.id },
                        raid.owner.takeUnless { it == target.id }, setOf(target.id))
                    else overview = data.copy(sessions = data.sessions.map {
                        if (it == target) it.copy(state = phase) else it
                    })
                    notifyPeers()
                    Codecs.ServerStopResultCodec.write(ServerStopResult(true))
                }
                "threads.set-status" -> {
                    val change = Codecs.ThreadStatusParamsCodec.read(params)
                    val old = threads[change.conversation] ?: return reject()
                    val updated = old.copy(status = change.status, statusChangedAt = clock())
                    threads[old.id] = updated
                    revision++
                    notifyPeers()
                    Codecs.ThreadRecordCodec.write(updated)
                }
                "messages.send" -> {
                    sends++
                    sendError?.let { return reject(it) }
                    val key = params.text("key")
                    val receipt = receipts[key]
                    if (receipt != null && receipt.first != params) return reject(-32009)
                    val target = params["conversation"]?.jsonPrimitive?.content?.let { threads[it] ?: return reject() }
                    val to = params.text("to")
                    if (receipt == null && (target != null && target.session != to ||
                        !(overview?.sessions?.any { it.id == to && it.state == SessionState.RUNNING } ?: (to == session))))
                        return reject(-32004)
                    val direct = params["delivery"]?.jsonPrimitive?.content == "direct"
                    if (direct && receipt == null) {
                        directSends++
                        if (params["kind"]?.jsonPrimitive?.content != "host" ||
                            params["type"]?.jsonPrimitive?.content.let { it != null && it != "text" }) return reject()
                        directRefusal?.let { directRefusal = null; return reject(-32009, it) }
                        if (directUnconfirmed) {
                            directUnconfirmed = false
                            pendingDirect[key] = params
                            return reject(-32011, "Direct delivery unconfirmed: the agent may have received the prompt")
                        }
                    }
                    if (direct && receipt == null && pendingDirect.remove(key)?.let { it != params } == true) return reject(-32009)
                    val message = receipt?.second ?: accept(params).also { receipts[key] = params to it }
                    if (dropNextReply) {
                        dropNextReply = false
                        return close()
                    }
                    Codecs.MailboxMessageCodec.write(message)
                }
                else -> return reject()
            }
            val reply = """{"jsonrpc":"2.0","id":$id,"result":$result}"""
            if (method == delayNext && (params.after() == 0uL || method == "communications.list")) {
                delayNext = null
                check(delayed == null)
                delayed = { if (this in peers) emit(reply) }
            } else {
                emit(reply)
            }
        }
    }

    private fun accept(params: JsonObject): MailboxMessage {
        val number = messages.size + 1
        val seq = number.toULong()
        val now = clock()
        val thread = params["conversation"]?.jsonPrimitive?.content?.let(threads::getValue)
        val direct = params["delivery"]?.jsonPrimitive?.content == "direct"
        val requested = params["thread_status"]?.jsonPrimitive?.content?.let { wire -> ThreadStatus.entries.single { it.wire == wire } }
        val message = MailboxMessage("m$number", thread?.id ?: "c$number", "host", params.text("to"), "Host", "lead",
            params["in_reply_to"]?.jsonPrimitive?.content, params.text("body"), seq, now,
            if (direct) MailboxState.COMPLETED else MailboxState.QUEUED, 0uL, null,
            kind = Field.Present(ThreadKind.HOST),
            readAt = if (direct) Field.Present(now) else Field.Missing,
            delivery = if (direct) Field.Present(MessageDelivery.DIRECT) else Field.Missing)
        messages.add(message)
        threads[message.conversation] = thread?.let {
            val status = requested ?: if (it.status == ThreadStatus.RESOLVED) ThreadStatus.OPEN else it.status
            it.copy(lastMessage = message.id, updatedAt = now, status = status,
                statusChangedAt = if (status != it.status) now else it.statusChangedAt)
        }
            ?: ThreadRecord(message.conversation, ThreadKind.HOST, message.recipient,
            params["subject"]?.jsonPrimitive?.content.orEmpty(), "host", now, seq, now, requested ?: ThreadStatus.OPEN, "host", now, message.id, 0uL)
        revision++
        if (!holdSendNotification) notifyPeers()
        return message
    }
}

private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
private fun JsonObject.after() = get("after")?.jsonPrimitive?.content?.toULong() ?: 0uL
