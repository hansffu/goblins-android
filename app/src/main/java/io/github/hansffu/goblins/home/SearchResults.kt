package io.github.hansffu.goblins.home

import io.github.hansffu.goblins.conversation.identity
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.host
import io.github.hansffu.goblins.ui.components.projectName

internal fun Overview.search(text: String): Results {
    val term = text.trim()
    if (term.isEmpty()) return Results(emptyList(), emptyList(), emptyList())
    return Results(
        goblins.filter { it.agentName.contains(term, ignoreCase = true) },
        projects.filter { it.projectName.contains(term, ignoreCase = true) },
        connected.flatMap { it.live?.conversations.orEmpty() }.filter { thread ->
            host(thread.goblin).identity(thread.goblin) != null && thread.subject.isNotBlank() && thread.subject.contains(term, ignoreCase = true) },
    )
}

internal data class Results(val goblins: List<Goblin>, val projects: List<ItemId>, val threads: List<Conversation>)
