package io.github.hansffu.goblins.sync

import io.github.hansffu.goblins.protocol.HostSession
import io.github.hansffu.goblins.protocol.RpcStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/** A second binary channel on the same authenticated transport as Host RPC. */
interface TerminalTransport : RpcStream {
    fun attachChat(session: String, instance: String): TerminalChannel = error("Chat unavailable")
    fun openUpload(session: String, instance: String, name: String, spec: Upload): TerminalChannel = error("Upload unavailable")
    fun openImage(session: String, instance: String, name: String): TerminalChannel = error("Images unavailable")
    fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel
    fun attachShared(session: String, instance: String, terminal: String, size: GridSize,
                     diagnostic: OutputStream): TerminalChannel = error("Shared attachment unavailable")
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
    val readSession: suspend () -> HostSession = { error("Main only") },
    val close: (suspend () -> Unit)? = null,
    val attachChat: () -> TerminalChannel = { error("Chat unavailable") },
    val openUpload: (Upload) -> TerminalChannel = { error("Upload unavailable") },
    val openImage: () -> TerminalChannel = { error("Images unavailable") },
    val resize: suspend (GridSize) -> Unit,
)

fun terminalCommand(session: String, instance: String, size: GridSize, shared: String? = null): String {
    // SSH exec invokes the user's shell. Neither ID may become an option or shell syntax.
    val id = Regex("[a-zA-Z0-9_][a-zA-Z0-9_.:-]*")
    require(id.matches(session) && id.matches(instance))
    if (shared != null) {
        require(shared.matches(Regex("t[0-9]+")) && size.rows <= 500 && size.cols <= 500)
        return "goblins terminal attach $session $shared --snapshot --size ${size.rows}x${size.cols}"
    }
    return "goblins attach $session --instance $instance --snapshot --size ${size.rows}x${size.cols}"
}

const val IMAGE_LIMIT = 4 * 1024 * 1024

private fun checkedId(value: String) = value.also {
    require(it.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.:-]*")))
}

// A remote PTY would merge the CLI's diagnostics into the JSON stream.
fun chatCommand(session: String, instance: String) =
    "env GOBLINS_NEW_TERMINAL=1 goblins attach ${checkedId(session)} --instance ${checkedId(instance)} 2>/dev/null"

// The shell inside the sandbox sees only a fixed program. The path arrives on stdin.
internal fun execCommand(session: String, instance: String, name: String) =
    "goblins exec --instance ${checkedId(instance)} --session ${checkedId(session)} ${checkedId(name)} -- "

fun imageCommand(session: String, instance: String, name: String) =
    execCommand(session, instance, name) +
        "sh -c 'IFS= read -r file && test -f \"\$file\" && exec head -c ${IMAGE_LIMIT + 1} -- \"\$file\"'"
