package io.github.hansffu.goblins.domain

data class WaitingItem(val goblin: Goblin, val conversation: Conversation? = null, val request: HostRequest? = null) {
    val id get() = conversation?.id ?: checkNotNull(request).id
    val since get() = conversation?.changedAt ?: checkNotNull(request).createdAt
    fun matches(send: Send): Boolean {
        if (send.goblin != goblin.id || send.target != id.remote) return false
        if (request != null) return send.decision != null && send.approval == request.approval
        if (send.decision != null || send.parent == null || send.direct) return false
        val latest = conversation?.latestInbox ?: return false
        return latest.id.remote == send.parent ||
            (conversation.answered && latest.parent == send.parent)
    }
    init { require((conversation == null) != (request == null)) }
}

class HostOverview(val entry: ServerEntry, val connection: Connection) {
    val live = connection as? Connection.Live
    val needsAttention = when (connection) {
        is Connection.Live -> false
        is Connection.Connecting -> connection.slow
        else -> true
    }
    val goblins = live?.goblins.orEmpty().associateBy { it.id }
    val conversations = live?.conversations.orEmpty().filter { it.goblin in goblins }
    val waiting = buildList {
        for (thread in conversations) {
            if (thread.status == "blocking" && !thread.answered) {
                add(WaitingItem(goblins.getValue(thread.goblin), conversation = thread))
            }
        }
        for (request in live?.requests.orEmpty()) {
            val goblin = goblins[request.goblin] ?: continue
            if (request.state == "pending" && request.approved == null) add(WaitingItem(goblin, request = request))
        }
    }
}

class Overview(entries: List<ServerEntry>, connections: Map<String, Connection>) {
    val home by lazy { Home(this) }
    val inbox by lazy { InboxSections(this) }
    val hosts = entries.map { HostOverview(it, connections.getValue(it.id)) }
    val attention = hosts.count { it.needsAttention }
    val connected = hosts.filter { it.live != null }
    val loadingMailbox = connected.any { it.live?.mailbox == MailboxFreshness.LOADING }
    val waiting = connected.flatMap { it.waiting }.sortedBy { it.since }
    val answered = connected.flatMap { host ->
        host.conversations.filter { it.status == "blocking" && it.answered }.map {
            WaitingItem(host.goblins.getValue(it.goblin), conversation = it)
        }
    }
    val done by lazy {
        connected.flatMap { host ->
            buildList {
                for (thread in host.conversations) {
                    val item = WaitingItem(host.goblins.getValue(thread.goblin), conversation = thread)
                    val byId = thread.messages.associateBy { it.id.remote }
                    var last: Message? = null
                    for (message in thread.messages) {
                        if (message.direct) continue
                        if (!message.fromHuman) last = message
                        else {
                            val question = if (message.parent == null) last else byId[message.parent]
                            if (question != null && !question.fromHuman && (question.question || question.blocking || message.blocking))
                                add(Done(item, question.body, message.body, message.createdAt))
                            last = null
                        }
                    }
                }
                for (request in host.live?.requests.orEmpty()) {
                    val goblin = host.goblins[request.goblin] ?: continue
                    val approved = request.approved ?: continue
                    add(Done(WaitingItem(goblin, request = request), request.detail,
                        if (approved) "Approved" else "Denied", request.decidedAt))
                }
            }
        }.sortedByDescending { it.time }
    }
    val goblins = connected.flatMap { it.goblins.values }
    val projects = goblins.mapNotNull { it.project }.distinct()
    val conversations = connected.flatMap { it.conversations }
}

data class Done(val item: WaitingItem, val asked: String, val answer: String, val time: Long?)
