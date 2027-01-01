package io.github.hansffu.goblins.chat

import kotlinx.serialization.json.*

/** One ordered viewer stream. Calls and callbacks run on the same dispatcher as UI actions. */
internal class Viewer(
    private val draft: ChatDraft,
    private val write: (ByteArray) -> Unit,
    child: String? = null,
    private val publish: (ChatView) -> Unit,
) {
    private var ready = false
    private var next = 0L
    private var seq = -1L
    var view = ChatView(child = child)
        private set

    private class Call(val success: (JsonObject) -> Unit, val failure: (Long, String) -> Unit)
    private val calls = mutableMapOf<Long, Call>()
    private val staleGroups = mutableSetOf<String>()
    private val visible = mutableSetOf<String>()
    private val following = mutableSetOf<String>()
    private val dirty = mutableMapOf<String, Long>()
    private val repairing = mutableSetOf<String>()
    private val failed = mutableSetOf<String>()
    private val fetching = mutableMapOf<String, StringBuilder>()
    private val pages = mutableMapOf<String, Any>()

    private fun request(method: String, args: JsonObject, failure: (Long, String) -> Unit = ::report,
                        success: (JsonObject) -> Unit = {}) {
        check(ready)
        val id = ++next
        val bytes = (params {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", args)
        }.toString() + "\n").encodeToByteArray()
        if (bytes.size > 1024 * 1024) return failure(-32004, "Message too large. Shorten it and try again.")
        calls[id] = Call(success, failure)
        write(bytes)
    }

    private fun report(code: Long, message: String) {
        view = view.copy(error = message)
        if (code == -32002L) snapshot()
    }

    fun receive(frame: JsonObject) {
        require(frame.string("jsonrpc") == "2.0")
        val method = frame.string("method")
        if (!ready) {
            require(method == "ready" && "id" !in frame)
            if (frame.getValue("params").jsonObject.number("version") != 1L) throw IncompatibleViewer()
            ready = true
            snapshot()
        } else if (method != null) {
            require("id" !in frame)
            when (method) {
                "disconnected" -> throw ViewerLost()
                "events" -> if (view.online) events(frame.getValue("params").jsonObject)
                else -> if (view.online) snapshot()
            }
        } else {
            val call = calls.remove(frame.number("id")) ?: return // Pre-snapshot response.
            require(("result" in frame) xor ("error" in frame))
            val error = frame["error"]?.jsonObject
            if (error == null) call.success(frame.getValue("result").jsonObject)
            else {
                val code = error.number("code")
                if (code == -32001L) throw IncompatibleViewer()
                call.failure(code, error.string("message") ?: "Request failed")
            }
        }
        refresh()
    }

    private fun snapshot(limit: Int = 10) {
        calls.clear()
        following.clear()
        staleGroups.clear()
        fetching.clear()
        dirty.clear()
        repairing.clear()
        failed.clear()
        pages.clear()
        view = view.copy(online = false, actions = emptySet(), error = if (view.actions.isNotEmpty())
            "Check the queue and chat before retrying." else view.error)
        request("attach", params { put("version", 1); put("limit", limit) }, { code, _ ->
            if (code == -32004L && limit > 1) snapshot(limit / 2) else throw ViewerLost()
        }) {
            val data = wire.decodeFromJsonElement<Snapshot>(it)
            seq = data.seq
            val children = data.state.subagents.map { child -> child.sessionId }.toSet()
            view = ChatView(data.state, data.turns, data.cursor, online = true, error = view.error,
                generation = view.generation + 1, child = view.child?.takeIf(children::contains))
        }
    }

    private fun events(batch: JsonObject) {
        val n = batch.number("seq")
        if (n <= seq) return
        if (n != seq + 1) return snapshot()
        seq = n
        for (change in batch.getValue("changes").jsonArray) {
            val item = change.jsonObject
            when (item.string("type")) {
                "state" -> view = view.copy(agent = wire.decodeFromJsonElement(item.getValue("state")))
                "turn" -> replace(wire.decodeFromJsonElement(item.getValue("turn")))
                "remove" -> remove(checkNotNull(item.string("id")))
                "block", "append" -> changeBlock(item)
                "invalidate" -> {
                    val id = checkNotNull(item.string("id"))
                    if (id in following) dirty[id] = item.number("revision")
                }
                else -> return snapshot()
            }
        }
    }

    private fun turn(id: String) = view.turns.find { it.id == id }
        ?: view.groups.values.firstNotNullOfOrNull { group -> group.turns.find { it.id == id } }

    private fun remove(id: String) {
        view = view.copy(turns = view.turns.filterNot { it.id == id }, groups = (view.groups - id).mapValues { (_, g) ->
            g.copy(turns = g.turns.filterNot { it.id == id })
        })
        // A promoted child may itself have been the exclusive history cursor.
        val stale = view.groups.filterValues { it.cursor == id }.keys
        for (parent in stale) {
            pages.remove(parent)
            view = view.copy(groups = view.groups - parent)
        }
        pages.remove(id)
    }

    private fun replace(incoming: Turn) {
        // While collapsed the server can publish both start and completion
        // in one batch, without any corresponding child changes.
        if (incoming.kind == "activity" && incoming.id !in following) staleGroups.add(incoming.id)
        val old = turn(incoming.id)
        val index = old?.blocks?.indexOfFirst { it.id == incoming.before } ?: -1
        val updated = if (old != null && index >= 0)
            incoming.copy(blocks = old.blocks.take(index) + incoming.blocks, before = old.before) else incoming
        if (old != null && old.parent != updated.parent) remove(old.id)
        fun List<Turn>.upsert() = if (any { it.id == updated.id }) map { if (it.id == updated.id) updated else it }
            else this + updated
        val parent = updated.parent
        if (parent == null) view = view.copy(turns = view.turns.upsert())
        else {
            val group = view.groups[parent] ?: return
            view = view.copy(groups = view.groups + (parent to group.copy(turns = group.turns.upsert())))
        }
    }

    private fun changeBlock(item: JsonObject) {
        val turn = turn(checkNotNull(item.string("turnId"))) ?: return
        val full = item["block"]?.let { wire.decodeFromJsonElement<Block>(it) }
        val id = full?.id ?: checkNotNull(item.string("id"))
        val old = turn.blocks.find { it.id == id }
        val revision = full?.revision ?: item.number("revision")
        if (old == null && turn.before != null && revision > 1) return
        val updated = when {
            full != null -> full
            old == null -> return
            item.string("field") == "text" && revision == old.revision + 1 &&
                item.number("offset") == old.text.encodeToByteArray().size.toLong() ->
                old.copy(revision = revision, text = old.text + checkNotNull(item.string("text")))
            else -> {
                dirty[id] = revision
                repairing.add(id)
                return
            }
        }
        replace(turn.copy(blocks = if (old == null) turn.blocks + updated else
            turn.blocks.map { if (it.id == id) updated else it }))
    }

    private fun page(key: String, method: String, args: JsonObject, apply: (JsonObject) -> Unit) {
        if (!view.online || key in pages || key in failed) return
        val token = Any()
        pages[key] = token
        request(method, args, { code, reason ->
            if (pages.remove(key, token)) {
                val limit = args["limit"]?.jsonPrimitive?.int ?: 1
                if (code == -32004L && limit > 1)
                    page(key, method, JsonObject(args + ("limit" to JsonPrimitive(limit / 2))), apply)
                else {
                    failed.add(key)
                    report(code, reason)
                }
            }
        }) { if (pages.remove(key, token)) apply(it) }
    }

    fun history() {
        val cursor = view.cursor ?: return
        page("", "history", params { put("cursor", cursor); put("limit", 20) }) {
            val older = wire.decodeFromJsonElement<Page>(it)
            if (view.cursor == cursor) view = view.copy(cursor = older.cursor,
                turns = older.turns.filter { turn(it.id) == null } + view.turns)
        }
        refresh()
    }

    fun blocks(id: String) {
        val before = turn(id)?.before ?: return
        page(id, "blocks", params { put("id", id); put("before", before) }) {
            val older = wire.decodeFromJsonElement<Turn>(it)
            val current = turn(id)
            if (current?.before == before && older.id == id) {
                val merged = current.copy(before = older.before, blocks = older.blocks + current.blocks)
                // A page may split a single run. Transfer its expansion to the
                // new first call, keeping already-open children visible.
                val first = view.shown(current).rows().firstOrNull()
                if (first != null && first.key in view.openWork) {
                    val row = view.shown(merged).rows().first { it.work.any { call -> call.id == first.work.first().id } }
                    view = view.copy(openWork = view.openWork - first.key + row.key)
                }
                replace(merged)
            }
        }
    }

    private fun activity(id: String, cursor: String?, limit: Int) {
        following.add(id)
        page(id, "activity", params {
            put("id", id)
            if (cursor != null) put("cursor", cursor)
            put("limit", limit)
        }) {
            val result = wire.decodeFromJsonElement<Page>(it)
            require(result.turns.all { it.parent == id })
            val existing = view.groups[id]
            val group = when {
                cursor != null -> Background(result.turns.filter { turn(it.id) == null } + existing?.turns.orEmpty(), result.cursor)
                // A new background turn can start with only tools. Keep the
                // previous answer in place until the first assistant text.
                existing != null && result.turns.none { it.hasAnswer } && existing.latest != null ->
                    Background(existing.turns.filterNot { old -> result.turns.any { it.id == old.id } } + result.turns,
                        existing.cursor)
                else -> Background(result.turns, result.cursor)
            }
            view = view.copy(groups = view.groups + (id to group))
            if (cursor == null) staleGroups.remove(id)
        }
    }

    fun older(id: String) {
        if (!view.online || id !in view.expanded) return
        activity(id, view.groups[id]?.cursor ?: return, 20)
        refresh()
    }

    fun visible(id: String, shown: Boolean) {
        if (shown) visible.add(id) else visible.remove(id)
        refresh()
    }

    fun toggleWork(row: TranscriptRow) {
        if (!view.online) return
        if (row.key in view.openWork) {
            val ids = row.work.map { it.id }.toSet()
            repairing.removeAll(ids)
            view = view.copy(openWork = view.openWork - row.key, expanded = view.expanded - ids)
            ids.mapNotNull { view.anchors[it] }.forEach { closeChild(it.sessionId) }
        } else view = view.copy(openWork = view.openWork + row.key)
        refresh()
    }

    fun toggleChild(id: String) {
        if (!view.online) return
        if (id in view.openChildren) closeChild(id)
        else view = view.copy(openChildren = view.openChildren + id)
        refresh()
    }

    private fun closeChild(id: String) {
        view = view.copy(openChildren = view.openChildren - id)
        releaseChild(id)
    }

    /** Show one subagent full screen, or the parent again with null. */
    fun open(id: String?) {
        val previous = view.child
        view = view.copy(child = id)
        if (previous != null && previous != id) releaseChild(previous)
        refresh()
    }

    // Both places share expansion state. Drop it once neither shows the child.
    private fun releaseChild(id: String) {
        if (id == view.child || id in view.openChildren) return
        val child = view.agent?.subagents?.find { it.sessionId == id } ?: return
        view = view.copy(expanded = view.expanded - child.parts.map { it.id }.toSet(),
            openWork = view.openWork.filterNot { it.startsWith(child.workKey) }.toSet())
    }

    fun toggle(id: String) {
        if (!view.online) return
        failed.remove(id)
        val opening = id !in view.expanded
        view = view.copy(expanded = if (opening) view.expanded + id else view.expanded - id)
        if (id in view.groups) {
            if (opening) {
                val group = view.groups.getValue(id)
                if (group.cursor != null) activity(id, group.cursor, 20)
                else activity(id, null, maxOf(1, group.turns.size.coerceAtMost(100)))
            } else {
                pages.remove(id)
                // Keep the visible answer. Reload hidden work on the next expansion.
                val group = view.groups.getValue(id)
                val retained = group.turns.takeLastWhile { it != group.latest }
                val rest = listOfNotNull(group.latest) + retained
                if (rest.isNotEmpty() && rest.size < group.turns.size)
                    view = view.copy(groups = view.groups + (id to Background(rest, rest.first().id)))
            }
        }
        refresh()
    }

    // Find the last answer from actual assistant blocks, including earlier windows
    // of a tool-heavy turn. Never use the truncated assessment or mailbox text.
    private fun followGroup(summary: Turn, wanted: MutableSet<String>, displayed: MutableList<Turn>) {
        val id = summary.id
        val group = view.groups[id]
        val open = id in view.expanded
        val live = summary.active || open
        if (group == null || id in staleGroups || live && id !in following) activity(id, null, 1)
        if (group != null) {
            val latest = group.latest
            val incomplete = group.turns.asReversed().takeWhile { it != latest }.firstOrNull { it.before != null }
                ?: latest?.takeIf { it.before != null }
            if (incomplete != null) blocks(incomplete.id)
            else if (latest == null && group.cursor != null) activity(id, group.cursor, 1)
            if (open) displayed.addAll(group.turns) else if (latest != null) displayed.add(latest)
        }
        if (live || id in pages) wanted.add(id)
    }

    private fun refresh() {
        if (view.online) {
            val wanted = mutableSetOf<String>()
            val displayed = mutableListOf<Turn>()
            for (turn in view.turns) {
                if (turn.kind == "activity") {
                    if (turn.id in visible || turn.active || turn.id in view.expanded)
                        followGroup(turn, wanted, displayed)
                } else displayed.add(turn)
            }
            val pending = view.agent!!.pending.mapNotNull { it.block }
            wanted.addAll(pending)
            val previews = displayed.flatMap { view.shown(it).blocks }.associateBy { it.id }.toMutableMap()
            for ((id, block) in previews) {
                if (id in view.expanded || block.truncated && block.kind in listOf("assistant", "user") ||
                    id in repairing) wanted.add(id)
            }
            val parts = mutableSetOf<String>()
            for (child in view.agent!!.subagents) {
                if (child.sessionId != view.child && child.sessionId !in view.openChildren) continue
                for (part in child.parts) {
                    val block = view.loaded[part.id]
                    if (block != null) previews[part.id] = block
                    // Tool titles come from any loaded preview. Load thoughts and results when opened.
                    if (part.id in view.expanded || part.id in repairing || block == null && !part.thinking ||
                        block?.truncated == true && !part.work) parts.add(part.id)
                }
            }
            wanted.addAll(parts)
            for (id in following - wanted) {
                following.remove(id)
                pages.remove(id)
                fetching.remove(id)
                dirty.remove(id)
                repairing.remove(id)
                request("collapse", params { put("id", id) })
            }
            view = view.copy(details = view.details.filterKeys { it in wanted })
            for (id in wanted) {
                if (id !in previews && id !in pending && id !in parts) continue
                // The server disconnects a viewer with too much unread output.
                if (id in parts && id !in view.expanded && id !in pending && fetching.size >= 8) continue
                val detail = view.details[id]
                if (detail == null || detail.revision < (previews[id]?.revision ?: 0) || id in dirty)
                    fetch(id)
            }
        }
        view = view.copy(loading = pages.keys + fetching.keys, missing = failed.toSet())
        publish(view)
    }

    private fun fetch(id: String) {
        if (id in fetching || id in failed) return
        following.add(id)
        val buffer = StringBuilder()
        fetching[id] = buffer
        fun chunk(revision: Long?, offset: Long) {
            request("block", params {
                put("id", id)
                put("follow", true)
                if (revision != null) { put("revision", revision); put("offset", offset) }
            }, { code, reason ->
                if (fetching.remove(id, buffer) && !(code == -32002L && revision != null)) {
                    failed.add(id)
                    // A new snapshot cannot restore a missing child body. Show the gap in place.
                    val optional = view.agent?.let { agent -> agent.pending.none { it.block == id } &&
                        agent.subagents.any { child -> child.parts.any { it.id == id } } } == true
                    if (code != -32002L || !optional) report(code, reason)
                }
            }) { response ->
                if (fetching[id] !== buffer) return@request
                val part = wire.decodeFromJsonElement<Chunk>(response)
                if (part.id != id || part.offset != offset || revision != null && part.revision != revision ||
                    part.next != null && (part.next <= offset || part.next != offset + part.data.encodeToByteArray().size)) {
                    fetching.remove(id)
                    return@request
                }
                buffer.append(part.data)
                if (part.next != null) return@request chunk(part.revision, part.next)
                fetching.remove(id)
                val block = wire.decodeFromString<Block>(buffer.toString())
                require(block.id == id && block.revision == part.revision)
                if ((dirty[id] ?: 0) <= block.revision) {
                    dirty.remove(id)
                    repairing.remove(id)
                }
                view = view.copy(details = view.details + (id to block))
                val owner = (view.turns + view.groups.values.flatMap { it.turns })
                    .find { turn -> turn.blocks.any { it.id == id } }
                if (owner != null) replace(owner.copy(blocks = owner.blocks.map {
                    if (it.id == id && !it.truncated && it.revision <= block.revision) block else it
                }))
            }
        }
        chunk(null, 0)
    }

    fun dismiss() {
        failed.clear()
        view = view.copy(error = null)
        refresh()
    }

    private fun mutate(method: String, args: JsonObject = params {}, success: (List<String>) -> Unit = {}) {
        // Steering may wait for cancellation before replying. Keep both
        // correlations live, and let only the interrupt return queued text.
        if (method == "interrupt") {
            if (!view.canInterrupt) return
        } else if (!view.enabled) return
        view = view.copy(actions = view.actions + method, error = null)
        request(method, args, { code, reason ->
            view = view.copy(actions = view.actions - method)
            report(code, reason)
        }) {
            success(wire.decodeFromJsonElement<Accepted>(it).returned)
            view = view.copy(actions = view.actions - method)
        }
        refresh()
    }

    fun submit() {
        if (!draft.ready) return
        val accepted = draft.submitted()
        mutate("submit", params { put("text", draft.message()) }) { accepted() }
    }

    fun steer() {
        if (view.agent?.queue?.isNotEmpty() == true) mutate("steer", params { put("text", "") })
    }

    fun remove(entry: Queued, edit: Boolean) {
        if (view.agent?.queue?.contains(entry) == true)
            mutate("remove", params { put("id", entry.id) }) { if (edit) draft.append(it) }
    }

    fun interrupt() {
        if (view.agent?.status == "working") mutate("interrupt", success = draft::append)
    }

    fun stop(id: String) {
        if (view.agent?.subagents?.find { it.sessionId == id }?.stoppable == true)
            mutate("stop", params { put("id", id) })
    }

    fun resume() {
        if (view.agent?.status == "paused") mutate("continue")
    }

    fun configure(control: Control, value: String) {
        if (control.supported && control.options.any { it.id == value } && view.agent?.controls?.contains(control) == true)
            mutate("configure", params { put("id", control.id); put("value", value) })
    }

    fun decide(item: Decision, choice: String, content: JsonObject? = null) {
        if (view.agent?.pending?.contains(item) != true) return
        if (item.block != null && (item.block !in view.details || item.block in view.loading || item.block in failed)) return
        if (item.form == null) {
            if (item.options.any { it.id == choice })
                mutate("answer", params { put("id", item.id); put("option", choice) })
        } else if (choice in listOf("accept", "cancel", "decline") && (choice == "accept") == (content != null)) {
            mutate("respond", params {
                put("id", item.id); put("action", choice)
                if (content != null) put("content", content)
            })
        }
    }
}
