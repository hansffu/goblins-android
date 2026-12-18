package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.domain.Goblin
import io.github.hansffu.goblins.protocol.*
import kotlinx.coroutines.*

fun validTerminalName(name: String) = name.isEmpty() ||
    (name.matches(Regex("[a-z][a-z0-9_-]{0,31}")) && !name.matches(Regex("t[0-9]+")))

/** Bound to a single subscribed connection and running session. */
class SharedTerminals internal constructor(
    private val scope: CoroutineScope,
    private val client: HostClient,
    private val session: String,
    private val current: () -> Goblin?,
) {
    private suspend fun <P, R> call(method: Method<P, R>, params: P, guard: (Goblin) -> Unit = {}): R {
        // Cancelling an in-flight HostClient call tears down the whole RPC stream.
        val owner = currentCoroutineContext().job
        return scope.async {
            client.call(method, params) {
                owner.ensureActive()
                guard(checkNotNull(current()))
            }.also { checkNotNull(current()) }
        }.await()
    }

    suspend fun list() = call(Host.TerminalsList, SessionSelectorParams(session)).terminals

    suspend fun create(name: String): SessionTerminal {
        require(validTerminalName(name))
        val params = if (name.isEmpty()) HostTerminalCreateParams(session)
            else HostTerminalCreateParams(session, name = Field.Present(name))
        return call(Host.TerminalsCreate, params)
    }

    suspend fun preview(id: String): String? {
        val result = call(Host.TerminalsRead, HostTerminalReadParams(session, id,
            Field.Present(TerminalReadSource.RECENT), Field.Present(2uL))) { it.record(id) }
        return result.text.lineSequence().lastOrNull { it.isNotBlank() }
            ?.takeIf { current()?.terminals?.any { row -> row.id == id } == true }
    }

    private fun Goblin.record(id: String) = terminals.single { it.id == id }

    internal suspend fun detach(id: String, confirmed: () -> Boolean) {
        check(call(Host.TerminalsDetach, HostTerminalTargetParams(session, id)) {
            check(confirmed() && it.record(id).attached)
        }.accepted)
    }

    internal suspend fun resize(id: String, size: GridSize) {
        require(size.rows <= 500 && size.cols <= 500)
        check(call(Host.TerminalsResize, HostTerminalResizeParams(session, id,
            size.rows.toUShort(), size.cols.toUShort())) { check(it.record(id).attached) }.accepted)
    }

    internal suspend fun close(id: String) {
        check(call(Host.TerminalsClose, HostTerminalTargetParams(session, id)) { it.record(id) }.accepted)
    }
}
