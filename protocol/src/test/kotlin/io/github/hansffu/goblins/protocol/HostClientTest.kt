package io.github.hansffu.goblins.protocol

import java.io.IOException
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

// Hand-authored independently of the generated bindings and production framing.
private const val HELLO = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"api":1}}"""
private const val INITIALIZED = """{"jsonrpc":"2.0","id":1,"result":{"api":1,"instance":"a","role":"host","configuration":null,"features":["state-subscribe"],"extra":true,"limits":{"header":256,"body":65536,"frame_seconds":3,"depth":32,"response_body":1048576,"calls":0,"connections":32,"sessions":64,"output_queue":2097152,"snapshot":921600,"terminal_buffer":65536,"future":null}}}"""
private const val SNAPSHOT = """{"instance":"a","sessions":[],"permissions":[],"raids":[],"scopes":[],"messaging":{"audit_failed":false,"raid_audit_failed":false,"revision":18446744073709551615}}"""
private const val INITIAL = """{"jsonrpc":"2.0","id":2,"result":{"subscription":"s","sequence":0,"snapshot":$SNAPSHOT}}"""
private const val CHANGED = """{"jsonrpc":"2.0","method":"state.changed","params":{"subscription":"s","sequence":1,"snapshot":$SNAPSHOT}}"""
private const val ERROR = """{"jsonrpc":"2.0","id":3,"error":{"code":-32009,"message":"désaccord","data":true}}"""
private const val STATUS = """{"jsonrpc":"2.0","id":4,"result":{"instance":"a","state":"running","sessions":0,"history":{"directory":null,"owner":false,"reason":"busy","new":1},"manifest":null,"worktrees_directory":null}}"""

private fun raw(body: String) = "Content-Length: ${body.encodeToByteArray().size}\r\n\r\n$body"

private class Script : RpcStream {
    val writes = Channel<String>(Channel.UNLIMITED)
    val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private var fragment = byteArrayOf()
    private var index = 0
    override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (index == fragment.size) {
            fragment = incoming.receiveCatching().getOrNull() ?: return -1
            index = 0
        }
        val count = minOf(7, length, fragment.size - index)
        fragment.copyInto(buffer, offset, index, index + count)
        index += count
        return count
    }

    var stallWrites = false
    override suspend fun write(bytes: ByteArray) {
        if (stallWrites) awaitCancellation()
        writes.send(bytes.decodeToString())
    }
    override fun close() { incoming.close() }
    suspend fun send(vararg bodies: String) =
        incoming.send(bodies.joinToString("", transform = ::raw).encodeToByteArray())

    suspend fun connect(scope: CoroutineScope, reply: String = INITIALIZED): HostClient {
        send(reply)
        val client = HostClient.connect(scope, this)
        assertEquals(raw(HELLO), writes.receive())
        return client
    }

    suspend fun subscribe(client: HostClient, scope: CoroutineScope) {
        val call = scope.async { client.call(Host.StateSubscribe, EmptyParams) }
        assertEquals(raw("""{"jsonrpc":"2.0","id":2,"method":"state.subscribe","params":{}}"""), writes.receive())
        send(INITIAL)
        assertEquals(0uL, call.await().sequence)
    }
}

class HostClientTest {
    @Test fun retainedEventsKeepRawData() {
        val codec = Codecs.CommunicationsEventCodec
        for ((kind, data) in listOf(
            "raid.created" to """{"future":[null,1]}""",
            "raid.created" to "false",
            "session.started" to """{"session":"s","extra":2}""",
            "future" to "[1,2]",
        )) {
            val event = parseObject("""{"instance":"a","sequence":1,"timestamp":2,"kind":"$kind","actor":"x","sessions":[],"data":$data}""")
            assertEquals(event, codec.write(codec.read(event)))
            assertFails { codec.read(kotlinx.serialization.json.JsonObject(event - "sequence")) }
        }
    }

    @Test fun invalidMutationAndUnknownEnumAreCallLocal() = runTest {
        val script = Script()
        script.connect(this).use { client ->
            val mutation = async {
                assertFailsWith<InvalidResult> {
                    client.call(Host.MessagesSend, MailboxSendParams("k", Field.Present("s"), "hi"))
                }
            }
            script.writes.receive()
            script.send("""{"jsonrpc":"2.0","id":2,"result":{}}""")
            assertEquals("messages.send", mutation.await().method)
            val unknown = async { assertFailsWith<InvalidResult> { client.call(Host.ServerStatus, EmptyParams) } }
            script.writes.receive()
            script.send(STATUS.replace("\"id\":4", "\"id\":3").replace("running", "future"))
            assertEquals("server.status", unknown.await().method)
            val good = async { client.call(Host.ServerStatus, EmptyParams) }
            script.writes.receive()
            script.send(STATUS)
            assertEquals("a", good.await().instance)
        }
    }

    @Test fun internalTimeoutsAreIoFailuresAndCallerDeadlineSurvives() = runTest {
        assertFailsWith<IOException> { HostClient.connect(this, Script()) }
        assertFailsWith<TimeoutCancellationException> {
            withTimeout(100) { HostClient.connect(this, Script()) }
        }
        val script = Script()
        val client = script.connect(this)
        script.stallWrites = true
        assertFailsWith<IOException> { client.call(Host.ServerStatus, EmptyParams) }
        assertFailsWith<IOException> { client.changes.first() }
    }

    @Test fun slowChunksShareOneFrameDeadline() = runTest {
        for (gap in listOf(1400L, 1600L)) {
            val script = Script()
            script.connect(this).use { client ->
                script.subscribe(client, this)
                val bytes = raw(CHANGED).encodeToByteArray()
                script.incoming.send(bytes.copyOfRange(0, 40))
                delay(gap)
                script.incoming.send(bytes.copyOfRange(40, 80))
                delay(gap)
                if (gap * 2 < FRAME_MS) {
                    script.incoming.send(bytes.copyOfRange(80, bytes.size))
                    assertEquals(1uL, client.changes.first().sequence)
                } else {
                    assertFailsWith<IOException> { client.changes.first() }
                }
            }
        }
    }

    @Test fun duplicateSubscribeAndChangesAfterSubscriptionEnds() = runTest {
        for (stop in listOf(false, true)) {
            val script = Script()
            val client = script.connect(this)
            script.subscribe(client, this)
            assertFailsWith<IllegalArgumentException> { client.call(Host.StateSubscribe, EmptyParams) }
            assertTrue(script.writes.tryReceive().isFailure)
            val end = async {
                if (stop) client.call(Host.ServerStop, EmptyParams)
                else client.call(Host.StateUnsubscribe, StateUnsubscribeParams("s"))
            }
            script.writes.receive()
            script.send("""{"jsonrpc":"2.0","id":3,"result":{"accepted":true}}""", CHANGED)
            end.await()
            assertFailsWith<IOException> { client.changes.first() }
        }
    }

    @Test fun invalidSubscriptionResultIsFatal() = runTest {
        val script = Script()
        val client = script.connect(this)
        val call = async { assertFailsWith<IOException> { client.call(Host.StateSubscribe, EmptyParams) } }
        script.writes.receive()
        script.send("""{"jsonrpc":"2.0","id":2,"result":{}}""")
        assertFalse(call.await() is InvalidResult)
        assertFailsWith<IOException> { client.changes.first() }
    }

    @Test fun uncorrelatedErrorRetainsDiagnosticsAndCloses() = runTest {
        val script = Script()
        val client = script.connect(this)
        val call = async { assertFailsWith<IOException> { client.call(Host.ServerStatus, EmptyParams) } }
        script.writes.receive()
        script.send(ERROR.replace("\"id\":3", "\"id\":null"))
        val reason = call.await()
        assertFalse(reason is RpcError)
        val fault = assertIs<UncorrelatedError>(reason).fault
        assertEquals(-32009, fault.code)
        assertEquals("désaccord", fault.message)
        assertEquals(fault.data, assertFailsWith<UncorrelatedError> { client.changes.first() }.fault.data)
    }

    @Test fun compatibleHostLimitsKeepLocalCaps() = runTest {
        Script().connect(this, INITIALIZED.replace("65536", "131072").replace("1048576", "2097152")
            .replace("256", "512").replace("seconds\":3", "seconds\":4")).close()
        assertFailsWith<IOException> { Script().connect(this, INITIALIZED.replace("65536", "8192")) }
        assertFailsWith<IOException> { Script().connect(this, INITIALIZED.replace("seconds\":3", "seconds\":2")) }
    }

    @Test fun methodLimitsCountEncodedBodyOnly() {
        for ((name, limit) in listOf("messages.send" to 65536, "terminals.send" to 65536,
            "communications.list" to 65536, "threads.future" to 16384, "sessions.get" to 16384)) {
            val body = "é".repeat((limit - 8) / 2)
            frame(parseObject("""{"x":"$body"}"""), requestLimit(name))
            assertFails { frame(parseObject("""{"x":"${body}x"}"""), requestLimit(name)) }
        }
    }

    @Test fun compatibleResultsAndStrictKnownFields() {
        val threads = Json.decodeFromString(Host.ThreadsList.result, """{"threads":[],"cursor":3,"future":1}""")
        assertEquals(3uL, threads.cursor)
        assertFails { Json.decodeFromString(Host.ThreadsList.result, """{"threads":[],"cursor":null}""") }
        val history = Json.decodeFromString(Codecs.HistoryStatusCodec,
            """{"owner":true,"directory":"/h","keep":0,"recording":false}""")
        assertIs<OwnedHistory>(history)
        assertFails { Json.decodeFromString(Codecs.TerminalWaitResultCodec, """{"status":"unknown"}""") }
        assertFails { Json.decodeFromString(Codecs.TerminalDimensionCodec, "501") }
        assertFails { Json.decodeFromString(Codecs.OperationKeyCodec, "\"bad key\"") }
        assertFails { Json.decodeFromString(Codecs.InboxHeadCodec, """["id",2,3]""") }
        assertEquals(InboxHead("id", 2uL), Json.decodeFromString(Codecs.InboxHeadCodec, """["id",2]"""))
    }

    @Test fun mailboxByteLimitsAndClaimChecks() {
        val send = MailboxSendParams("k", Field.Present("agent"), "é".repeat(4096))
        validateMailbox(send)
        validateMailbox(send.copy(kind = Field.Present(ThreadKind.HOST)))
        assertFails { validateMailbox(send.copy(kind = Field.Present(ThreadKind.GOBLIN))) }
        val direct = send.copy(kind = Field.Present(ThreadKind.HOST), delivery = Field.Present(MessageDelivery.DIRECT))
        validateMailbox(direct)
        validateMailbox(direct.copy(type = Field.Present(MessageType.TEXT)))
        validateMailbox(send.copy(delivery = Field.Present(MessageDelivery.INBOX)))
        assertFails { validateMailbox(direct.copy(kind = Field.Missing)) }
        assertFails {
            validateMailbox(direct.copy(type = Field.Present(MessageType.QUESTION),
                question = Field.Present(MessageQuestion("c", emptyList()))))
        }
        assertFails { validateMailbox(send.copy(body = send.body + "x")) }
        assertFails { validateMailbox(send.copy(key = "bad key")) }
        assertFails { validateMailbox(MailboxClaimParams("k", "id", 0u)) }
        assertFails { validateMailboxReply(MailboxNextResult(null, 1u)) }
    }

    @Test fun malformedErrorsAndMissingFeatures() = runTest {
        val script = Script()
        script.connect(this, INITIALIZED.replace("state-subscribe", "something-new")).use { client ->
            assertFailsWith<IllegalArgumentException> { client.call(Host.StateSubscribe, EmptyParams) }
            assertTrue(script.writes.tryReceive().isFailure)
        }
        for (bad in listOf("""{"code":"-1","message":"bad"}""", """{"code":1}""",
            """{"code":1,"message":"bad","unexpected":0}""", "null")) {
            assertFailsWith<IOException> {
                Script().connect(this, """{"jsonrpc":"2.0","id":1,"error":$bad}""")
            }.also { assertFalse(it is RpcError) }
        }
    }

    @Test fun disconnectFailsPendingAndQueuedCalls() = runTest {
        val script = Script()
        val client = script.connect(this)
        val calls = List(2) { async { assertFailsWith<IOException> { client.call(Host.ServerStatus, EmptyParams) } } }
        script.writes.receive()
        script.close()
        calls.awaitAll()
        assertTrue(script.writes.tryReceive().isFailure)
    }

    @Test fun sequentialCallsAndInterleavedChanges() = runTest {
        val script = Script()
        script.connect(this).use { client ->
            script.subscribe(client, this)
            val first = async { assertFailsWith<RpcError> { client.call(Host.ServerStatus, EmptyParams) } }
            val second = async { client.call(Host.ServerStatus, EmptyParams) }
            assertContains(script.writes.receive(), """"id":3""")
            assertTrue(script.writes.tryReceive().isFailure)
            script.send(CHANGED, ERROR)
            val change = client.changes.first()
            assertEquals(ULong.MAX_VALUE, change.snapshot.messaging.revision)
            val error = first.await()
            assertEquals(Errors.StaleOrConflictingOperation, error.code)
            assertEquals("désaccord", error.message)
            assertContains(script.writes.receive(), """"id":4""")
            script.send(STATUS)
            assertIs<UnavailableHistory>(second.await().history)
            script.send(CHANGED.replace("sequence\":1", "sequence\":2"))
            assertEquals(2uL, client.changes.first().sequence)
        }
    }

    @Test fun invalidSubscriptionFailsClosed() = runTest {
        for (bad in listOf(
            CHANGED.replace("\"s\"", "\"other\""), CHANGED.replace("\"a\"", "\"b\""),
            CHANGED.replace("\"sequence\":1", "\"sequence\":2"),
            CHANGED.replace("state.changed", "exec.signal"),
            CHANGED.replace("\"params\"", "\"id\":3,\"params\""),
        )) {
            val script = Script()
            val client = script.connect(this)
            script.subscribe(client, this)
            script.send(bad)
            assertFailsWith<IOException> { client.changes.first() }
            assertFailsWith<IOException> { client.call(Host.ServerStatus, EmptyParams) }
        }
    }

    @Test fun badHandshakeOrReplyIsFatal() = runTest {
        for (bad in listOf(
            INITIALIZED.replace("\"id\":1", "\"id\":2"),
            INITIALIZED.replace("\"id\":1", "\"id\":\"1\""),
            INITIALIZED.replace("\"id\":1", "\"id\":1,\"error\":{}"),
            INITIALIZED.replace("2.0", "1.0"), INITIALIZED.replace("host", "sandbox"),
            INITIALIZED.replace("\"api\":1", "\"api\":2"),
            INITIALIZED.replace("\"calls\":0", "\"calls\":2"),
            INITIALIZED.replace("\"configuration\":null,", ""),
            INITIALIZED.replace("65536", "\"65536\""),
            INITIALIZED.replace("\"header\":256", "\"header\":256,\"header\":256"),
            "[]", "null", "{", "{}{}", "{\"x\":" + "[".repeat(32) + "]".repeat(32) + "}",
        )) assertFailsWith<IOException>(bad) { Script().connect(this, bad) }
    }

    @Test fun malformedAndTruncatedFrames() = runTest {
        for (bad in listOf(
            "Content-Length: -1\r\n\r\n", "Content-Length: 1048577\r\n\r\n",
            "Content-Length: 1\r\nContent-Length: 1\r\n\r\n1",
            "Content-Length: 12\r\n\r\n{}", "X".repeat(257), "Content-Length: 2\n\n{}",
        )) {
            val script = Script()
            script.incoming.send(bad.encodeToByteArray())
            script.close()
            assertFailsWith<IOException> { HostClient.connect(this, script) }
        }
        val script = Script()
        script.incoming.send("Content-Length: 1\r\n\r\n".encodeToByteArray() + 0xff.toByte())
        assertFailsWith<IOException> { HostClient.connect(this, script) }
    }

    @Test fun idleHasNoDeadlineButPartialFrameDoes() = runTest {
        val script = Script()
        val client = script.connect(this)
        delay(6000)
        script.subscribe(client, this)
        script.incoming.send(byteArrayOf(67))
        assertFailsWith<IOException> { client.changes.first() }
    }

    @Test fun localRefusalsDoNotWriteAndCancellationClosesStream() = runTest {
        val script = Script()
        val client = script.connect(this)
        assertFailsWith<IllegalArgumentException> { client.call(Host.SessionsExec, ExecParams("s")) }
        assertFailsWith<IllegalArgumentException> {
            client.call(Host.SessionsGet, SessionSelectorParams("é".repeat(8192)))
        }
        assertFailsWith<IllegalArgumentException> {
            client.call(Host.TerminalsSend, HostTerminalSendParams("s", "t", Field.Present("x".repeat(65536))))
        }
        assertTrue(script.writes.tryReceive().isFailure)
        val call = launch {
            client.call(Host.TerminalsSend, HostTerminalSendParams("s", "t", Field.Present("é".repeat(9000))))
        }
        val wire = script.writes.receive()
        assertEquals(raw(wire.substringAfter("\r\n\r\n")), wire)
        call.cancelAndJoin()
        assertFailsWith<IOException> { client.changes.first() }
    }

    @Test fun generatedCodecsPreservePresenceAndIntegerTokens() {
        val codec = Host.MessagesSend.params
        val absent = MailboxSendParams("k", body = "hi")
        assertEquals("""{"key":"k","body":"hi"}""", Json.encodeToString(codec, absent))
        val explicit = absent.copy(conversation = Field.Present(null))
        val wire = """{"key":"k","body":"hi","conversation":null}"""
        assertEquals(wire, Json.encodeToString(codec, explicit))
        assertEquals(explicit, Json.decodeFromString(codec, wire))
        assertFails { Json.decodeFromString(codec, wire.replace("conversation", "to")) }
        assertFails { Json.decodeFromString(codec, wire.replace("conversation", "other")) }
        val snapshot = Json.decodeFromString(Codecs.StateSnapshotCodec, SNAPSHOT)
        assertContains(Json.encodeToString(Codecs.StateSnapshotCodec, snapshot), "18446744073709551615")
        for (bad in listOf("-1", "18446744073709551616", "1.0", "1e1", "\"1\"")) {
            assertFails { Json.decodeFromString(Codecs.StateSnapshotCodec, SNAPSHOT.replace("18446744073709551615", bad)) }
        }
        assertFails { Json.decodeFromString(Host.ServerStop.result, """{"accepted":false}""") }
    }
}
