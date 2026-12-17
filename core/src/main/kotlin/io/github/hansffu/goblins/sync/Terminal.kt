package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.protocol.HostSession
import io.github.hansffu.goblins.protocol.RpcStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/** A second binary channel on the same authenticated transport as Host RPC. */
interface TerminalTransport : RpcStream {
    fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel
}

interface TerminalChannel : Closeable {
    val input: InputStream
    val output: OutputStream
    val exitStatus: Int
    fun abort() = close()
}

data class GridSize(val cols: Int, val rows: Int) {
    init { require(cols in 1..1000 && rows in 1..1000) }
}

class TerminalTarget internal constructor(
    val connectionId: Long,
    val attach: (GridSize, OutputStream) -> TerminalChannel,
    val detachConsumer: suspend (stillConfirmed: () -> Boolean) -> Unit,
    val readSession: suspend () -> HostSession,
    val resize: suspend (GridSize) -> Unit,
)

fun terminalCommand(session: String, instance: String, size: GridSize): String {
    // SSH exec invokes the user's shell. Neither ID may become an option or shell syntax.
    val id = Regex("[a-zA-Z0-9_][a-zA-Z0-9_.:-]*")
    require(id.matches(session) && id.matches(instance))
    return "goblins attach $session --instance $instance --snapshot --size ${size.rows}x${size.cols}"
}
