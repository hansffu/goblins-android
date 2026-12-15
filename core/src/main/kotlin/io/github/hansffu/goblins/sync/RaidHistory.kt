package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.protocol.*
import kotlinx.serialization.json.*

// Communications keeps open payloads for older logs. Decode only current, attributable changes.
private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

// One accumulator per connection. Each pass stops at the first page’s high-water
// mark so an active Server cannot postpone publication indefinitely.
internal class RaidLog(private val entry: String, private val instance: String) {
    private val messages = linkedMapOf<String, Exchange>()
    private val invited = mutableSetOf<Pair<ItemId, ItemId>>()
    private val founders = mutableMapOf<ItemId, ItemId>()
    private fun id(remote: String) = ItemId(entry, remote)
    private var cursor = 0uL
    private var incomplete = false
    private var missingReplies = false

    suspend fun refresh(client: HostClient): RaidHistory {
        var until: ULong? = null
        do {
            val page = client.call(Host.CommunicationsList, CommunicationsListParams(Field.Present(cursor)))
            if (until == null) until = page.latest
            if (page.oldest > 1uL || page.cursor < cursor) incomplete = true
            if (page.cursor <= cursor) {
                if (page.latest > cursor) incomplete = true
                break
            }
            append(page)
            cursor = page.cursor
        } while (cursor < until)
        return snapshot()
    }

    fun snapshot(failed: Boolean = false) = RaidHistory(messages.values.toList(),
        if (incomplete || failed) emptySet() else invited.toSet(), incomplete || failed, missingReplies)

    private fun append(page: CommunicationsPageResult) {
        var sequence = cursor
        for (event in page.events) {
            if (event.instance != instance || event.sequence <= sequence || event.sequence > page.cursor) {
                incomplete = true
                continue
            }
            if (event.sequence != sequence + 1uL) incomplete = true
            sequence = event.sequence
            val data = event.data as? JsonObject ?: continue
            val raid = data.string("raid")?.let(::id)
            val session = data.string("session")?.let(::id)
            when (event.kind) {
                "raid.dissolved" -> if (raid != null) {
                    founders.remove(raid)
                    invited.removeAll { it.first == raid }
                }
                "raid.created" -> if (raid != null) data.string("owner")?.let { founders[raid] = id(it) }
                "raid.left", "raid.joined" -> if (raid != null && session != null) {
                    invited.remove(raid to session)
                    if (event.kind == "raid.joined" && event.actor == "host" && data["created_by"] == JsonNull &&
                        raid in founders && founders[raid] != session) invited.add(raid to session)
                }
                "message.accepted", "message.replied" -> {
                    val change = data["change"] as? JsonObject ?: continue
                    val replying = event.kind == "message.replied"
                    if (!replying && change.string("route") != "raid") continue
                    val message = runCatching {
                        Codecs.MailboxMessageCodec.read(change.getValue("message"))
                    }.getOrNull() ?: continue
                    if (message.kind == Field.Present(ThreadKind.HOST) ||
                        listOf(message.sender, message.recipient).any { it in setOf("host", "goblins", "") }) continue
                    val target = if (replying) {
                        val parent = messages[change.string("completed")]
                        if (parent == null) {
                            missingReplies = true
                            continue
                        }
                        if (message.inReplyTo != parent.id || id(message.sender) != parent.recipient ||
                            id(message.recipient) != parent.sender) continue
                        parent.raid
                    } else change.string("raid")?.let(::id) ?: continue
                    messages.putIfAbsent(message.id, Exchange(message.id, target, id(message.sender),
                        id(message.recipient), message.senderName, message.recipientName,
                        message.createdAt.toLong(), message.body))
                    if (messages.size > 512) {
                        messages.remove(messages.keys.first())
                        incomplete = true
                    }
                }
            }
        }
        if (sequence != page.cursor) incomplete = true
    }
}
