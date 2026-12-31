package io.github.hansffu.goblins

import io.github.hansffu.goblins.persistence.SavedHost
import io.github.hansffu.goblins.sync.*
import com.jcraft.jsch.*
import io.github.hansffu.goblins.domain.*
import io.github.hansffu.goblins.protocol.RpcStream
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class Backend(context: android.content.Context? = null) {
    val tailnet = EmbeddedTailnet(context)
    val seed = emptyList<SavedHost>()
    fun publicKey(alias: String, create: Boolean) = phonePublicKey(alias, create)
    fun delete(alias: String) {
        require(alias.startsWith(PREFIX))
        keyStore().deleteEntry(alias)
    }
    fun cleanup(keep: Set<String>) {
        val keys = keyStore()
        keys.aliases().toList().filter { it.startsWith(PREFIX) && it !in keep }.forEach(keys::deleteEntry)
    }

    suspend fun open(entry: ServerEntry): RpcStream = coroutineScope {
        val transport = Ssh(entry, tailnet)
        suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { transport.close() }
            launch(Dispatchers.IO) {
                try {
                    transport.connect(this)
                    result.resume(transport)
                } catch (failure: Exception) {
                    transport.close()
                    result.resumeWithException(failure)
                }
            }
        }
    }
}

internal class Pin(
    private val expected: String,
    private val onVerified: () -> Unit = {},
) : HostKeyRepository {
    var verified = false
        private set
    var failure: Connection? = null
        private set
    override fun check(host: String, key: ByteArray): Int {
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        val seen = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        if (expected == seen) {
            verified = true
            onVerified()
            return HostKeyRepository.OK
        }
        failure = if (expected.isEmpty()) Connection.Verify(seen, HostKey(host, key).type) else Connection.KeyChanged
        return HostKeyRepository.CHANGED
    }
    override fun getHostKey() = emptyArray<HostKey>()
    override fun getHostKey(host: String?, type: String?) = getHostKey()
    override fun getKnownHostsRepositoryID() = "Phone"
    override fun add(hostkey: HostKey?, ui: UserInfo?) = error("Read-only")
    override fun remove(host: String?, type: String?) = error("Read-only")
    override fun remove(host: String?, type: String?, key: ByteArray?) = error("Read-only")
}

// Only local protocol signals count. Never interpret banner text or follow server links.
internal fun signInFailure(pin: Pin, failure: Exception, expired: Boolean): Connection? {
    pin.failure?.let { return it }
    if (!pin.verified) return null
    val timeout = generateSequence<Throwable>(failure) { it.cause }.any { it is SocketTimeoutException }
    val refused = if (failure is JSchSessionDisconnectException) {
        failure.reasonCode in setOf(7, 11, 13, 14, 15)
    } else failure is JSchException && (failure.message?.startsWith("Auth ") == true ||
        failure.message?.startsWith("USERAUTH fail") == true)
    return if (expired || timeout || refused) Connection.SignInFailed else null
}

internal fun execFailure(failure: Exception, exit: Int): Exception =
    if (exit >= 0 || failure is JSchException && failure.message == "failed to send channel request")
        ConnectionFailure(Connection.NoServer)
    else failure

// SSH stdout EOF and exit-status are separate messages. Give the session reader a
// brief window inside the RPC initialization deadline. Closure alone proves no exit.
internal suspend fun checkInitialEof(exitStatus: () -> Int, closed: () -> Boolean) {
    withTimeoutOrNull(250L) {
        while (!closed() && exitStatus() < 0) delay(10L)
    }
    currentCoroutineContext().ensureActive()
    if (exitStatus() >= 0) throw ConnectionFailure(Connection.NoServer)
}

private class Ssh(private val entry: ServerEntry, private val tailnet: EmbeddedTailnet) : TerminalTransport, SocketFactory {
    private val direct = if (entry.embedded) null else Socket()
    @Volatile private var streams: TailnetStreams? = null
    @Volatile private var closed = false
    private val jsch = JSch()
    private val session = jsch.getSession(entry.user, entry.label, 22)
    private lateinit var input: InputStream
    private lateinit var output: OutputStream

    override fun createSocket(host: String, port: Int): Socket {
        direct?.let {
            it.connect(InetSocketAddress(host, port), 15_000)
            return it
        }
        val channel = tailnet.connect(host, port)
        streams = TailnetStreams(channel)
        if (closed) {
            streams?.close()
            throw IOException("Connection cancelled")
        }
        return channel.socket()
    }
    override fun getInputStream(socket: Socket) = streams?.input ?: socket.getInputStream()
    override fun getOutputStream(socket: Socket) = streams?.output ?: socket.getOutputStream()

    private fun closeSocket() {
        closed = true
        runCatching { direct?.close() ?: streams?.close() }
    }

    private lateinit var exec: ChannelExec
    private var received = false
    @Volatile private var expired = false

    override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream) =
        openTerminal(terminalCommand(session, instance, size), diagnostic)

    override fun attachShared(session: String, instance: String, terminal: String, size: GridSize, diagnostic: OutputStream) =
        openTerminal(terminalCommand(session, instance, size, terminal), diagnostic)

    override fun attachChat(session: String, instance: String) =
        openTerminal(chatCommand(session, instance), OutputStream.nullOutputStream(), pty = true)

    override fun openUpload(session: String, instance: String, name: String, spec: Upload) =
        openTerminal(spec.command(session, instance, name), OutputStream.nullOutputStream())

    override fun openImage(session: String, instance: String, name: String) =
        openTerminal(imageCommand(session, instance, name), OutputStream.nullOutputStream())

    private fun openTerminal(command: String, diagnostic: OutputStream, pty: Boolean = false): TerminalChannel {
        val channel = this.session.openChannel("exec") as ChannelExec
        try {
            channel.setPty(pty)
            channel.setCommand(command)
            channel.setErrStream(diagnostic, true)
            val terminal = object : TerminalChannel {
                override val input = channel.inputStream
                override val output = channel.outputStream
                override val exitStatus get() = channel.exitStatus
                @Synchronized override fun abort() {
                    // SSH EOF isn't terminal EOF on a raw PTY. Tell only our attach
                    // relay to exit before closing its channel, even on cancellation.
                    if (pty && channel.isConnected && !channel.isClosed)
                        runCatching { channel.sendSignal("HUP") }
                    channel.disconnect()
                }
                override fun close() {
                    try {
                        output.close() // EOF releases only this attachment.
                        val deadline = System.nanoTime() + 2_000_000_000L
                        while (!channel.isClosed && channel.exitStatus < 0 && System.nanoTime() < deadline)
                            Thread.sleep(20)
                    } finally {
                        channel.disconnect()
                    }
                }
            }
            channel.connect(10_000)
            return terminal
        } catch (failure: Exception) {
            channel.disconnect()
            throw failure
        }
    }


    fun connect(scope: CoroutineScope) {
        session.setSocketFactory(this)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("server_host_key", "ssh-ed25519,ecdsa-sha2-nistp256,rsa-sha2-512,rsa-sha2-256")
        session.setConfig("kex", "curve25519-sha256,ecdh-sha2-nistp256,diffie-hellman-group14-sha256")
        session.setConfig("PreferredAuthentications", if (entry.keyAlias == null) "" else "publickey")
        entry.keyAlias?.let {
            session.setConfig("enable_auth_none", "no")
            session.setConfig("PubkeyAcceptedAlgorithms", "rsa-sha2-512,rsa-sha2-256")
            try {
                jsch.addIdentity(PhoneKey(it, keyStore()), null)
            } catch (_: Exception) {
                throw ConnectionFailure(Connection.SignInFailed)
            }
        }
        session.serverAliveInterval = 15_000
        session.serverAliveCountMax = 2
        // Banner traffic can keep a socket read timeout from firing indefinitely.
        val deadline = scope.launch(start = CoroutineStart.LAZY) {
            delay(20_000)
            expired = true
            closeSocket()
        }
        val pin = Pin(entry.fingerprint) { deadline.start() }
        session.setHostKeyRepository(pin)
        try {
            session.connect(20_000)
        } catch (failure: Exception) {
            signInFailure(pin, failure, expired)?.let { throw ConnectionFailure(it) }
            throw failure
        } finally {
            deadline.cancel()
        }
        exec = session.openChannel("exec") as ChannelExec
        try {
            exec.setPty(false)
            exec.setErrStream(OutputStream.nullOutputStream(), true)
            exec.setCommand("goblins rpc --stdio")
            input = exec.inputStream
            output = exec.outputStream
            exec.connect(10_000)
        } catch (failure: Exception) {
            throw execFailure(failure, exec.exitStatus)
        }
    }

    override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = runInterruptible(Dispatchers.IO) { input.read(buffer, offset, length) }
        if (count > 0) received = true
        if (!received && count < 0) checkInitialEof({ exec.exitStatus }, { exec.isClosed })
        return count
    }

    override suspend fun write(bytes: ByteArray) = coroutineScope {
        suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { close() }
            launch(Dispatchers.IO) {
                try {
                    output.write(bytes)
                    output.flush()
                    result.resume(Unit)
                } catch (failure: Exception) {
                    result.resumeWithException(failure)
                }
            }
        }
    }

    override fun close() {
        closeSocket()
        session.disconnect()
    }
}
