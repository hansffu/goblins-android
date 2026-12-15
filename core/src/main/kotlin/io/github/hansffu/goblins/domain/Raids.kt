package io.github.hansffu.goblins.domain

data class RaidMember(val id: ItemId, val name: String, val configuration: String,
    val role: String?, val creator: ItemId?, val running: Boolean)

data class Roster(val instance: String, val raid: Raid, val generation: ULong,
    val owner: ItemId?, val members: List<RaidMember>, val formerOwner: ItemId?) {
    fun member(id: ItemId) = members.singleOrNull { it.id == id }
}

data class Exchange(val id: String, val raid: ItemId, val sender: ItemId, val recipient: ItemId,
    val from: String, val to: String, val time: Long, val body: String) {
    fun involves(id: ItemId) = sender == id || recipient == id
}

data class RaidHistory(val messages: List<Exchange>, val invited: Set<Pair<ItemId, ItemId>>,
    val incomplete: Boolean, val missingReplies: Boolean = false)

val rolePattern = Regex("[a-z][a-z0-9-]{0,31}")

sealed interface RaidAction {
    data class Owner(val id: ItemId) : RaidAction
    data class Remove(val id: ItemId) : RaidAction
    data class Role(val id: ItemId, val role: String) : RaidAction
    data class Add(val choices: Map<Goblin, String?>) : RaidAction
    data class Dissolve(val stop: Boolean) : RaidAction
    data class Stop(val ids: Set<ItemId>) : RaidAction
}

fun Connection.Live.roster(id: ItemId) = rosters.singleOrNull { it.raid.id == id }

// Only evidence reviewed on Invite belongs here. An activity update is incidental.
fun Goblin.canStillInvite(current: Goblin?) = current != null && current.id == id &&
    current.agentName == agentName && current.configuration == configuration && current.project == project &&
    current.phase == SessionPhase.RUNNING && phase == current.phase && raid == null && current.raid == null

fun Connection.Live.allows(expected: Roster, action: RaidAction): Boolean {
    if (instance != expected.instance || roster(expected.raid.id) != expected) return false
    fun running(id: ItemId) = expected.member(id)?.running == true &&
        goblins.singleOrNull { it.id == id }?.raid == expected.raid
    return when (action) {
        is RaidAction.Owner -> running(action.id) && action.id != expected.owner
        is RaidAction.Remove -> running(action.id)
        is RaidAction.Role -> running(action.id) && rolePattern.matches(action.role)
        is RaidAction.Dissolve -> expected.members.isNotEmpty()
        is RaidAction.Stop -> expected.raid.paused && action.ids.isNotEmpty() && action.ids.all(::running)
        is RaidAction.Add -> !expected.raid.paused && action.choices.size in 1..16 &&
            action.choices.all { (candidate, role) ->
                candidate.id.entry == expected.raid.id.entry && candidate.raid == null &&
                    candidate.canStillInvite(goblins.singleOrNull { it.id == candidate.id }) &&
                    (role == null || rolePattern.matches(role))
            }
    }
}

val Send.raidOperation get() = operation.remote.startsWith("raid-")
