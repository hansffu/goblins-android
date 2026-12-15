package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.protocol.*
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal class WorkLauncher(private val client: HostClient, private val actions: ActionStore,
    private val work: RunWork, private val live: () -> Connection.Live?) {

    suspend fun start(awaitSession: suspend (ItemId) -> Goblin?, send: suspend (ItemId) -> Delivery): RunResult {
        val entry = work.project.entry
        val config = work.config
        val raid = work.raid
        val op = Send(ItemId(entry, "run-" + UUID.randomUUID()), work.project, work.identity, instance = work.instance)
        val stale = RunResult.Refused("Check the Host, Configuration and Raid. Nothing was started.")
        val unsent = if (work.message.isBlank()) "" else " First message was not sent."
        val unknown = RunResult.Incomplete("Couldn’t confirm whether it started.$unsent Check Home before trying again.", true)
        if (!work.accepts(live()) || !config.valid || !work.project.remote.startsWith("/")) return stale
        var recorded = false
        val reply = try {
            if (raid != null) {
                val current = client.call(Host.RaidsMembers, RaidSelectorParams(raid.name))
                if (current.id != raid.id.remote || current.paused) return stale
            }
            val params = HostLaunchParams(op.operation.remote, config.manifest, name = Field.Present(config.name),
                cwd = Field.Present(work.project.remote), rows = 32u, cols = 100u, detached = Field.Present(true),
                raid = raid?.let { Field.Present(it.name) } ?: Field.Missing,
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
            session.raid?.id != raid?.id -> {
                val status = raid?.let { "is running but isn’t in ${it.name}" } ?: "is running in an unexpected Raid"
                incomplete("${reply.agentName} $status.$unsent", false)
            }
            work.message.isBlank() -> RunResult.Done(id.remote, null)
            else -> when (val delivery = send(id)) {
                is Delivery.Sent -> RunResult.Done(id.remote, delivery.conversation)
                Delivery.NotSent -> incomplete("Running. First message was not sent.", false).copy(canRetryMessage = true)
                else -> incomplete("Running. First message delivery is unconfirmed. It won’t be sent again.", true)
            }
        }
        if (session != null) actions.resolve(op)
        return result
    }
}
