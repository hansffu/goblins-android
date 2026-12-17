package io.github.hansffu.goblins.domain

import java.time.Instant
import java.time.ZoneId

class InboxSections(overview: Overview) {
    val needsYou = overview.waiting
    val waitingForAnswer = needsYou.filter { it.conversation != null }
    val requests = needsYou.filter { it.request != null }

    val openConversations = buildList {
        val waitingIds = waitingForAnswer.mapTo(mutableSetOf()) { it.id }
        for (host in overview.connected) {
            for (thread in host.conversations) {
                if (thread.status == "resolved" || thread.id in waitingIds) continue
                add(WaitingItem(host.goblins.getValue(thread.goblin), conversation = thread))
            }
        }
    }.sortedByDescending { it.conversation!!.lastActivity }

    val allCount = needsYou.size + openConversations.size
    val conversationCount = waitingForAnswer.size + openConversations.size

    val history = buildList {
        for (host in overview.connected) {
            for (thread in host.conversations) {
                if (thread.status == "resolved")
                    add(WaitingItem(host.goblins.getValue(thread.goblin), conversation = thread))
            }
            for (request in host.live?.requests.orEmpty()) {
                val goblin = host.goblins[request.goblin] ?: continue
                if (request.approved != null) add(WaitingItem(goblin, request = request))
            }
        }
    }.sortedByDescending { it.historyTime }

    fun decidedToday(now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Int {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return history.count { item ->
            item.request?.decidedAt?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today } == true
        }
    }
}

val Conversation.lastActivity get() = maxOf(changedAt, messages.lastOrNull()?.createdAt ?: changedAt)

// A decision already present on connection can have no known time. Sort it last.
val WaitingItem.historyTime get() = conversation?.changedAt ?: request?.decidedAt
