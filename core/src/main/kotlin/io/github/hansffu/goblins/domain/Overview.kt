package io.github.hansffu.goblins.domain

data class WaitingItem(val goblin: Goblin, val conversation: Conversation? = null, val request: HostRequest? = null) {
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
            if (thread.status == "blocking" && thread.messages.lastOrNull()?.fromHuman == false) {
                add(WaitingItem(goblins.getValue(thread.goblin), conversation = thread))
            }
        }
        for (request in live?.requests.orEmpty()) {
            val goblin = goblins[request.goblin] ?: continue
            if (request.state == "pending") add(WaitingItem(goblin, request = request))
        }
    }
}

class Overview(entries: List<ServerEntry>, connections: Map<String, Connection>) {
    val home by lazy { Home(this) }
    val hosts = entries.map { HostOverview(it, connections.getValue(it.id)) }
    val attention = hosts.count { it.needsAttention }
    val connected = hosts.filter { it.live != null }
    val refreshing = connected.any { it.live?.mailbox != MailboxFreshness.CURRENT }
    val waiting = connected.flatMap { it.waiting }
    val goblins = connected.flatMap { it.goblins.values }
    val projects = goblins.mapNotNull { it.project }.distinct()
    val conversations = connected.flatMap { it.conversations }
}
