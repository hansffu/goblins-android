package io.github.hansffu.goblins.sync

import kotlinx.coroutines.*

const val UPLOAD_LIMIT = 20 * 1024 * 1024
private const val PREFIX = "/tmp/goblins-chat-"
val uploadPath = Regex("""$PREFIX[A-Za-z0-9]{12}\.[a-z0-9]{1,10}""")

data class Upload(val size: Int, val extension: String) {
    init {
        require(size in 0..UPLOAD_LIMIT)
        require(Regex("[a-z0-9]{1,10}").matches(extension))
    }

    // No filename or path from the picker reaches either shell. An early EOF
    // (including cancellation) must never be acknowledged as a complete file.
    fun command(session: String, instance: String, name: String): String {
        val script = """
            set -eu
            umask 077
            file=$(mktemp ${PREFIX}XXXXXXXXXXXX.$extension)
            if head -c ${size + 1} > "${'$'}file" && test "$(wc -c < "${'$'}file")" -eq $size; then
                printf "%s\n" "${'$'}file"
            else
                rm -f -- "${'$'}file"
                exit 1
            fi
        """.trimIndent()
        return execCommand(session, instance, name) + "sh -c '$script'"
    }

    fun response(bytes: ByteArray): String {
        val path = bytes.decodeToString(throwOnInvalidSequence = true).removeSuffix("\n")
        require(bytes.lastOrNull() == 10.toByte() && uploadPath.matches(path) && path.endsWith(".$extension"))
        return path
    }
}

suspend fun TerminalTarget.upload(bytes: ByteArray, extension: String, progress: (Int) -> Unit): String =
    withContext(Dispatchers.IO) {
        val spec = Upload(bytes.size, extension)
        withTimeout(90_000) {
            val channel = openUpload(spec)
            val guard = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { if (!this@withTimeout.isActive) channel.abort() }
            }
            try {
                runInterruptible {
                    var offset = 0
                    while (offset < bytes.size) {
                        ensureActive()
                        val count = minOf(64 * 1024, bytes.size - offset)
                        channel.output.write(bytes, offset, count)
                        offset += count
                        progress(offset)
                    }
                    channel.output.close()
                    val answer = channel.input.readNBytes(80)
                    val path = spec.response(answer)
                    channel.close()
                    check(channel.exitStatus == 0)
                    path
                }
            } catch (failure: Exception) {
                channel.abort()
                throw failure
            } finally {
                guard.cancel()
            }
        }
    }
