package io.github.hansffu.goblins.protocol

import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** A correlated error reply. Transport failure after dispatch leaves the outcome unknown. */
class RpcError(val code: Int, message: String, val data: JsonElement?) : IOException(message)

/** A server diagnostic without a usable request ID. The connection is lost. */
class UncorrelatedError(val fault: RpcError) :
    IOException("Uncorrelated error ${fault.code}: ${fault.message}", fault)

/** A correlated success body was unreadable. Mutation acceptance remains unknown. */
class InvalidResult(val method: String, cause: Exception) :
    IOException("Invalid result for $method, outcome unknown", cause)

class InvalidHandshake(cause: Exception, val api: UInt? = null) : IOException("Incompatible Host handshake", cause)
class InvalidSnapshot(cause: Exception) : IOException("Invalid Host snapshot", cause)

private suspend fun <T : Any> timedIo(operation: String, block: suspend () -> T): T =
    withTimeoutOrNull(FRAME_MS) { block() } ?: throw IOException("$operation timed out")

private class Pending(
    val id: Long,
    val success: (JsonElement) -> Unit,
    val failure: (Throwable) -> Unit,
)

internal fun requestLimit(name: String): Int = when (name) {
    "threads.list", "threads.get", "threads.set-status",
    "messages.list", "messages.read", "messages.send", "messages.get", "messages.reply",
    "inbox.next", "inbox.status", "inbox.list", "inbox.complete", "inbox.requeue",
    "communications.list", "terminals.send" -> 65536
    else -> 16384
}

/** One initialized Host stdio connection. Never retries or reconnects. */
class HostClient private constructor(private val stream: RpcStream, conflateSnapshots: Boolean) : Closeable {
    private val calls = Mutex()
    private var nextId = 1L
    private var pending: Pending? = null
    private var closed: IOException? = null
    @Volatile private var subscription: StateSubscribeResult? = null
    private val updates = Channel<StateChangedParams>(capacity = if (conflateSnapshots) Channel.CONFLATED else 8)

    /** Collect once. By default overflow fails the connection. Conflation keeps the latest validated snapshot. */
    val changes = updates.receiveAsFlow()
    lateinit var initialization: InitializeResult
        private set

    companion object {
        suspend fun connect(scope: CoroutineScope, stream: RpcStream, conflateSnapshots: Boolean = false): HostClient {
            val client = HostClient(stream, conflateSnapshots)
            val reader = scope.launch { client.readLoop() }
            reader.invokeOnCompletion { client.close() }
            try {
                client.initialization = timedIo("Host initialization") {
                    client.exchange(Host.Initialize, InitializeParams(1u))
                }
                return client
            } catch (failure: Throwable) {
                client.close()
                throw failure
            }
        }
    }

    /** Record mutations after validation and admission, immediately before the first write attempt. */
    suspend fun <P, R> call(
        method: Method<P, R>,
        params: P,
        beforeWrite: () -> Unit = {},
    ): R = calls.withLock {
        require(method !== Host.Initialize && method !== Host.SessionsExec) {
            "${method.name} unavailable on initialized stdio"
        }
        if (method === Host.StateSubscribe) {
            require("state-subscribe" in initialization.features)
            require(subscription == null) { "Already subscribed" }
        }
        validateMailbox(params)
        exchange(method, params, beforeWrite)
    }

    private suspend fun <P, R> exchange(method: Method<P, R>, params: P, beforeWrite: () -> Unit = {}): R {
        val id = nextId++
        val bytes = frame(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method.name)
            put("params", method.params.write(params))
        }, requestLimit(method.name))
        val reply = CompletableDeferred<R>()
        currentCoroutineContext().ensureActive()
        synchronized(this) {
            closed?.let { throw it }
            beforeWrite()
            pending = Pending(id, success@{ element ->
                val result = try {
                    method.result.read(element).also(::validateMailboxReply)
                } catch (failure: RuntimeException) {
                    // These replies determine how the reader must interpret later frames.
                    when (method) {
                        Host.Initialize -> throw InvalidHandshake(failure,
                            ((element as? JsonObject)?.get("api") as? JsonPrimitive)?.content?.toUIntOrNull())
                        Host.StateSubscribe -> throw InvalidSnapshot(failure)
                        Host.StateUnsubscribe, Host.ServerStop -> throw failure
                        else -> reply.completeExceptionally(InvalidResult(method.name, failure))
                    }
                    return@success
                }
                // Install subscription state before the reader takes another frame.
                when (method) {
                    Host.Initialize -> handshake(result as InitializeResult)
                    Host.StateSubscribe -> snapshot {
                        val initial = result as StateSubscribeResult
                        require(subscription == null && initial.subscription.isNotEmpty())
                        require(initial.snapshot.instance == initialization.instance)
                        subscription = initial
                    }
                    Host.StateUnsubscribe, Host.ServerStop -> subscription = null
                }
                reply.complete(result)
            }, { reply.completeExceptionally(it) })
        }
        try {
            timedIo("RPC write") { stream.write(bytes) }
            return reply.await()
        } catch (failure: InvalidResult) {
            throw failure
        } catch (failure: RpcError) {
            throw failure
        } catch (failure: Throwable) {
            // A cancelled caller cannot leave an unread reply for the next call.
            terminate(IOException("RPC exchange interrupted", failure))
            throw failure
        }
    }

    private suspend fun readLoop() {
        try {
            while (currentCoroutineContext().isActive) {
                val message = stream.readFrame()
                require(message["jsonrpc"] == JsonPrimitive("2.0"))
                if ("method" in message) notifyChange(message) else receiveReply(message)
            }
        } catch (failure: Exception) {
            terminate(failure as? IOException ?: IOException("Host stream failed", failure))
        } finally {
            close()
        }
    }

    private fun receiveReply(message: JsonObject) {
        require(message.size == 3 && "id" in message)
        val fault = message["error"]?.jsonObject?.let { error ->
            require(error.keys.all { it == "code" || it == "message" || it == "data" })
            val code = intValue.read(error.getValue("code"))
            val description = textValue.read(error.getValue("message"))
            RpcError(code, description, error["data"])
        }
        if (message["id"] == JsonNull && fault != null) {
            throw UncorrelatedError(fault)
        }
        val call = synchronized(this) { checkNotNull(pending) }
        require(message["id"] == JsonPrimitive(call.id))
        if (fault != null) call.failure(fault) else call.success(message.getValue("result"))
        synchronized(this) { if (pending === call) pending = null }
    }

    private fun notifyChange(message: JsonObject) {
        val notification = Notifications.StateChanged
        require(message.keys.size == 3 && message["method"] == JsonPrimitive(notification.name))
        val previous = checkNotNull(subscription)
        val next = snapshot { notification.params.read(message.getValue("params")) }
        require(next.subscription == previous.subscription && next.snapshot.instance == previous.snapshot.instance)
        require(previous.sequence < ULong.MAX_VALUE && next.sequence == previous.sequence + 1u)
        check(updates.trySend(next).isSuccess) { "State consumer fell behind" }
        subscription = next
    }

    private fun terminate(reason: IOException) {
        val call = synchronized(this) {
            if (closed != null) return
            closed = reason
            pending.also { pending = null }
        }
        call?.failure?.invoke(reason)
        updates.close(reason)
        stream.close()
    }

    override fun close() = terminate(IOException("Host connection closed"))
}

private fun validateHost(result: InitializeResult) {
    require(result.api == 1u && result.role == EndpointRole.HOST && result.configuration == null)
    require(result.instance.isNotEmpty())
    with(result.limits) {
        require(calls == 0uL && header >= 256uL && frameSeconds >= 3uL && depth >= 32uL)
        require(body >= 65536uL && responseBody > 0uL)
    }
}

private fun handshake(result: InitializeResult) {
    try {
        validateHost(result)
    } catch (failure: IllegalArgumentException) {
        throw InvalidHandshake(failure, result.api)
    }
}

private inline fun <T> snapshot(decode: () -> T): T = try {
    decode()
} catch (failure: RuntimeException) {
    throw InvalidSnapshot(failure)
}
