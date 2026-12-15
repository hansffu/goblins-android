package io.github.hansffu.goblins

import io.github.hansffu.goblins.domain.*
import kotlinx.serialization.Serializable

@Serializable internal object Root
@Serializable internal object Hosts
@Serializable internal object AddHost
@Serializable internal object Search
@Serializable internal data class Profile(val entry: String, val instance: String, val goblin: String)
@Serializable internal data class NewThread(val entry: String, val instance: String, val goblin: String, val denial: String? = null)
@Serializable internal data class ThreadPage(val entry: String, val instance: String, val goblin: String, val thread: String)
@Serializable internal data class Review(val entry: String, val instance: String, val goblin: String, val request: String, val approval: String? = null, val history: Boolean = false)
@Serializable internal data class RaidPage(val entry: String, val instance: String, val raid: String)
@Serializable internal data class ActivityPage(val entry: String, val instance: String, val raid: String, val member: String? = null)
@Serializable internal data class Member(val entry: String, val instance: String, val raid: String, val goblin: String)
@Serializable internal data class Invite(val entry: String, val instance: String, val raid: String)
@Serializable internal data class Projects(val entry: String? = null, val instance: String? = null, val raid: String? = null)
@Serializable internal data class Setup(val entry: String, val instance: String, val project: String, val raid: String? = null)

internal fun Overview.host(entry: String, instance: String) =
    connected.singleOrNull { it.entry.id == entry && it.live?.instance == instance }

internal fun Overview.host(id: ItemId) = connected.single { it.entry.id == id.entry }
internal fun Overview.instance(id: ItemId) = checkNotNull(host(id).live).instance

internal fun Profile.thread(id: String) = ThreadPage(entry, instance, goblin, id)
internal fun Profile.afterRun(confirmedThread: String?): Any = confirmedThread?.let(::thread) ?: this

internal fun Overview.profile(id: ItemId) = Profile(id.entry, instance(id), id.remote)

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

@Serializable internal data class EditHost(val id: String)
