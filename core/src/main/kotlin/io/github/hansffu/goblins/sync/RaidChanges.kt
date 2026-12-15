package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.protocol.*
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal fun RaidRecord.roster(entry: String, instance: String): Roster {
    fun scoped(value: String) = ItemId(entry, value)
    return Roster(instance, Raid(scoped(id), name, paused, members.size), generation, owner?.let(::scoped),
        members.map { RaidMember(scoped(it.id), it.agentName, it.name, it.role,
            it.createdBy?.let(::scoped), it.state == "running") }, formerOwner?.let(::scoped))
}

internal class RaidChanges(private val client: HostClient, private val actions: ActionStore,
    private val expected: Roster, private val live: () -> Connection.Live?) {
    private val raid = expected.raid
    private val entry = raid.id.entry
    private val guard = Field.Present(raid.id.remote)
    private val generation = Field.Present(expected.generation)
    private val stale = "Raid or Member changed. Nothing was sent."
    private fun name(id: ItemId) = expected.member(id)?.name ?: id.remote

    // The pin has no conditional write for invite, kick, role or individual stop.
    // Read the roster again and check the subscription inside the serialized write hook.
    var unconfirmed = false
        private set

    private suspend fun send(description: String, targets: List<ItemId>,
        matches: (Roster) -> Boolean = { it == expected },
        valid: (Connection.Live) -> Boolean, block: suspend (() -> Unit) -> String?): String {
        val identity = targets.joinToString("") { "${it.remote.length}:${it.remote}" }
        val op = Send(ItemId(entry, "raid-" + UUID.randomUUID()), raid.id, description,
            expected.generation.toString(), approval = identity, instance = expected.instance)
        var recorded = false
        val unknown = "Unconfirmed · $description. Check the Raid before trying again."
        try {
            val fresh = client.call(Host.RaidsMembers, RaidSelectorParams(raid.name)).roster(entry, expected.instance)
            if (!matches(fresh)) return stale
            val result = block {
                val state = checkNotNull(live())
                check(state.instance == expected.instance && valid(state))
                synchronized(actions) {
                    check(actions.outstanding.value.values.none { it.raidOperation && it.goblin == raid.id &&
                        it.instance == expected.instance && it.body == description && it.target == op.target && it.approval == identity })
                    actions.record(op)
                    recorded = true
                    unconfirmed = true
                }
            } ?: return unknown
            actions.resolve(op)
            unconfirmed = false
            return result
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            if (!recorded) return if (live() == null) "Host disconnected. Nothing was sent." else stale
            if (error !is RpcError || error.code !in setOf(Errors.InvalidParams,
                    Errors.StaleRaidMembershipLivenessOrOwnershipConflict, Errors.RaidOrTargetAbsent,
                    Errors.RaidEventCapacity)) return unknown
            actions.resolve(op)
            unconfirmed = false
            return when (error.code) {
                Errors.StaleRaidMembershipLivenessOrOwnershipConflict, Errors.RaidOrTargetAbsent ->
                    "Server refused $description. Check that the Goblins are running and still eligible."
                Errors.RaidEventCapacity -> "Server event log full. Could not $description."
                else -> "Server rejected $description. Check the supplied values."
            }
        }
    }

    suspend fun applyChange(action: RaidAction): String {
        fun valid(state: Connection.Live) = state.allows(expected, action)
        if (live()?.let(::valid) != true) return stale
        return when (action) {
            is RaidAction.Owner -> send("make ${name(action.id)} owner", listOf(action.id), valid = ::valid) { before ->
                val result = client.call(Host.RaidsSetOwner, RaidSetOwnerParams(raid.name, action.id.remote,
                    guard, generation), before)
                if (result.id == raid.id.remote && result.owner == action.id.remote && !result.paused)
                    "${name(action.id)} is now Raid owner." else null
            }
            is RaidAction.Remove -> send("remove ${name(action.id)}", listOf(action.id), valid = ::valid) { before ->
                val result = client.call(Host.RaidsKick, RaidKickParams(raid.name, action.id.remote), before)
                if (!result.accepted || result.paused && result.dissolved) null else
                    "Removed ${name(action.id)}." + when {
                        result.dissolved -> " Raid dissolved."
                        result.paused -> " Raid paused."
                        else -> ""
                    }
            }
            is RaidAction.Dissolve -> send("dissolve ${raid.name} (stop Members = ${action.stop})",
                expected.members.map { it.id }, valid = ::valid) { before ->
                val result = client.call(Host.RaidsDestroy, RaidDestroyParams(raid.name, guard, generation,
                    Field.Present(action.stop)), before)
                if (!result.accepted) null else if (!action.stop) "Raid dissolved. Members keep running."
                else "Raid dissolved. Stop accepted for " +
                    result.stopped.joinToString { name(ItemId(entry, it)) }.ifEmpty { "no Members" } + "."
            }
            is RaidAction.Role -> role(action.id, action.role, expected)
            is RaidAction.Add -> invite(action)
            is RaidAction.Stop -> stop(action)
        }
    }

    private suspend fun role(id: ItemId, role: String, roster: Roster): String =
        send("set ${roster.member(id)?.name} to $role", listOf(id), { it == roster }, { state ->
            state.roster(raid.id) in reached && state.goblins.any { it.id == id }
        }) { before ->
            val result = client.call(Host.RaidsSetRole, RaidSetRoleParams(raid.name, id.remote, role), before)
                .roster(entry, expected.instance)
            if (result.raid.id != raid.id || result.member(id)?.role != role) null else {
                updated = result
                "Role set to $role."
            }
        }

    // The subscription may lag by several accepted writes in a single Invite.
    // The fresh raids.members reply must still match the last accepted roster exactly.
    private val reached = mutableListOf(expected)
    var updated: Roster? = null
        private set(value) {
            if (value != null) reached.add(value)
            field = value
        }

    private suspend fun invite(action: RaidAction.Add): String {
        val names = action.choices.keys.joinToString { it.agentName }
        val outcome = send("invite $names", action.choices.keys.map { it.id }, valid = { it.allows(expected, action) }) { before ->
            val result = client.call(Host.RaidsInvite, RaidInviteParams(raid.name,
                action.choices.keys.map { it.id.remote }), before).roster(entry, expected.instance)
            if (result.raid.id != raid.id) null else {
                updated = result
                "Invited $names."
            }
        }
        val joined = updated ?: return "$names · $outcome"
        return action.choices.map { (g, value) ->
            val member = joined.member(g.id)
            when {
                member == null -> "${g.agentName} was missing from the Server reply."
                value == null -> "Added ${g.agentName} (Invited)."
                else -> {
                    val result = role(g.id, value, checkNotNull(updated))
                    if (updated?.member(g.id)?.role == value) "Added ${g.agentName} as $value (Invited)."
                    else "Added ${g.agentName} (Invited). Role $value · $result"
                }
            }
        }.joinToString("\n")
    }

    private suspend fun stop(action: RaidAction.Stop): String {
        val submitted = mutableSetOf<ItemId>()
        return action.ids.map { id ->
            fun matches(current: Roster) = current.raid.id == raid.id && current.raid.paused &&
                (submitted.isNotEmpty() || current == expected) &&
                current.member(id)?.running == true &&
                current.members.filterNot { it.id in submitted } == expected.members.filterNot { it.id in submitted }
            val result = send("stop ${name(id)}", listOf(id), ::matches, { state ->
                state.roster(raid.id)?.let(::matches) == true && state.goblins.any { it.id == id }
            }) { before ->
                val response = client.call(Host.SessionsStop, SessionSelectorParams(id.remote), before)
                if (!response.accepted) null else {
                    submitted.add(id)
                    "Stop accepted."
                }
            }
            "${name(id)} · $result"
        }.joinToString("\n")
    }
}
