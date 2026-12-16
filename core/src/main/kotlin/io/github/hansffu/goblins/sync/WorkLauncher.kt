package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.protocol.*
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal class WorkLauncher(private val client: HostClient, private val actions: ActionStore,
    private val work: RunWork, private val live: () -> Connection.Live?) {

    suspend fun start(awaitSession: suspend (ItemId) -> Goblin?, send: suspend (ItemId, RunWork) -> Delivery): RunResult {
        val entry = work.project.entry
        val config = work.config
        val raid = work.raid
        val op = Send(ItemId(entry, "run-" + UUID.randomUUID()), work.project, work.identity, instance = work.instance)
        val stale = RunResult.Refused("Check the Host, Configuration and Raid. Nothing was started.")
        val unsent = if (work.message.isBlank()) "" else " First message was not sent."
        val unknown = RunResult.Incomplete("Couldn’t confirm whether it started.$unsent Check Home before trying again.", true)
        if (!work.accepts(live()) || !config.valid || !work.project.remote.startsWith("/")) return stale
        if (config.target != null && !config.matches(client.configurations()))
            return RunResult.Refused("Can’t confirm this Configuration. Open Change to check the current choices.")
        var recorded = false
        val reply = try {
            if (raid != null) {
                val current = client.call(Host.RaidsMembers, RaidSelectorParams(raid.name))
                if (current.id != raid.id.remote || current.paused) return stale
            }
            if (work.newRaid != null) {
                try {
                    client.call(Host.RaidsMembers, RaidSelectorParams(work.newRaid))
                    return RunResult.Refused("Raid ${work.newRaid} already exists. Choose another name.")
                } catch (error: RpcError) {
                    if (error.code != Errors.RaidOrTargetAbsent) return stale
                }
            }
            val params = HostLaunchParams(op.operation.remote, config.manifest, name = Field.Present(config.name),
                cwd = Field.Present(work.project.remote), rows = 32u, cols = 100u, detached = Field.Present(true),
                raid = work.raidName?.let { Field.Present(it) } ?: Field.Missing,
                options = if (config.options.isEmpty()) Field.Missing else Field.Present(config.options))
            client.call(Host.SessionsStart, params) {
                check(work.accepts(live()))
                synchronized(actions) {
                    check(actions.outstanding.value.values.none(work::matches))
                    actions.record(op)
                    recorded = true
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            if (!recorded) return if (actions.outstanding.value.values.any(work::matches)) unknown else stale
            if (error !is RpcError || error.code !in setOf(Errors.InvalidParameters, Errors.RecordAbsentOrNoLongerRetained))
                return unknown
            actions.resolve(op)
            return RunResult.Refused("Server refused Run. Check the Configuration, options, path and Raid.")
        }
        if (reply.session.isBlank() || reply.agentName.isBlank()) return unknown
        val id = ItemId(entry, reply.session)
        val session = awaitSession(id)
        fun incomplete(reason: String, uncertain: Boolean) =
            RunResult.Incomplete(reason, uncertain, id.remote, reply.agentName)
        val result = when {
            session == null -> incomplete("Server accepted Run. Running status is unconfirmed.$unsent", true)
            session.phase != SessionPhase.RUNNING -> {
                val status = when (session.phase) {
                    SessionPhase.STOPPING -> "is stopping"
                    SessionPhase.FAILED -> "failed to start"
                    else -> "started, then stopped"
                }
                incomplete("${reply.agentName} $status.$unsent", false)
            }
            else -> finish(session, unsent, send)
        }
        if (session != null) actions.resolve(op)
        return result
    }

    private suspend fun finish(session: Goblin, unsent: String, send: suspend (ItemId, RunWork) -> Delivery): RunResult {
        val id = session.id
        val name = session.agentName
        val state = live()
        val roster = session.raid?.let { state?.roster(it.id) }
        val confirmed = if (work.newRaid != null) {
            // Launch takes only a name. A concurrent creator could have won after our lookup.
            if (roster == null || roster.raid.name != work.newRaid || roster.owner != id) {
                val where = session.raid?.let { "in ${it.name}" } ?: "on its own"
                return RunResult.Incomplete("$name is running $where. Couldn’t confirm creation of ${work.newRaid} with $name as owner.$unsent",
                    true, id.remote, name)
            }
            work.copy(raid = roster.raid, newRaid = null)
        } else work
        val raid = confirmed.raid
        if (!confirmed.canMessage(state, id)) {
            val status = when {
                raid != null && session.raid?.id != raid.id -> "is running but isn’t in ${raid.name}"
                raid == null && session.raid != null -> "is running in an unexpected Raid"
                else -> "started. Check the Host and Raid before continuing"
            }
            return RunResult.Incomplete("$name $status.$unsent", state == null, id.remote, name)
        }
        val running = if (raid == null) "Running." else "$name is running in ${raid.name}."
        if (work.role != null && roster != null) {
            val changes = RaidChanges(client, actions, roster, live)
            val outcome = changes.applyChange(RaidAction.Role(id, work.role))
            if (changes.updated?.member(id)?.role != work.role)
                return RunResult.Incomplete("$running Role ${work.role} · $outcome$unsent",
                    changes.unconfirmed, id.remote, name, confirmedRaid = raid)
        }
        if (work.message.isBlank()) return RunResult.Done(id.remote, null)
        val status = running + (work.role?.let { " Role set to $it." } ?: "")
        return when (val delivery = send(id, confirmed)) {
            is Delivery.Sent -> RunResult.Done(id.remote, delivery.conversation)
            Delivery.NotSent -> RunResult.Incomplete("$status First message was not sent.", false,
                id.remote, name, canRetryMessage = true, confirmedRaid = raid)
            else -> RunResult.Incomplete("$status First message delivery is unconfirmed. It won’t be sent again.",
                true, id.remote, name, confirmedRaid = raid)
        }
    }
}

internal suspend fun HostClient.configurations(): Configurations {
    if ("configurations-list" !in initialization.features) return Configurations.Unsupported
    return try {
        val result = call(Host.ConfigurationsList, EmptyParams)
        Configurations.Available(result.configuration, result.targets)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: RpcError) {
        if (error.code == Errors.MethodNotFound) Configurations.Unsupported else Configurations.Unavailable
    } catch (_: java.io.IOException) {
        Configurations.Unavailable
    }
}
