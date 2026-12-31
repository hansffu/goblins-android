package io.github.hansffu.goblins

import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.RpcStream
import io.github.hansffu.goblins.sync.*
import java.io.*

internal class MockTransport(
    private val server: FakeServer,
    private val chat: MockChat = MockChat(),
    private val resources: android.content.res.Resources? = null,
) : TerminalTransport, RpcStream by server.connect() {
    override fun attachChat(session: String, instance: String) = chat.attach(server, session)

    override fun openUpload(session: String, instance: String, name: String, spec: Upload) = object : TerminalChannel {
        override val output = ByteArrayOutputStream()
        override val input by lazy {
            require(session == "s4" && name == "docs-writer" && output.size() == spec.size)
            val suffix = java.util.UUID.randomUUID().toString().takeLast(12)
            val path = "/tmp/goblins-chat-$suffix.${spec.extension}"
            check(chat.uploads.putIfAbsent(path, output.toByteArray()) == null)
            "$path\n".byteInputStream()
        }
        override val exitStatus = 0
        override fun close() = Unit
    }

    override fun openImage(session: String, instance: String, name: String) = object : TerminalChannel {
        override val output = ByteArrayOutputStream()
        override val input by lazy {
            require(session == "s4" && name == "docs-writer")
            val path = output.toString("UTF-8").removeSuffix("\n")
            if (path == "/tmp/goblin.png") checkNotNull(resources).openRawResource(R.drawable.stoneborn)
            else checkNotNull(chat.uploads[path]).inputStream()
        }
        override val exitStatus = 0
        override fun close() = input.close()
    }

    override fun attachShared(session: String, instance: String, terminal: String, size: GridSize,
                              diagnostic: OutputStream): TerminalChannel = object : TerminalChannel {
        override val input = PipedInputStream(65536)
        private val pipe = PipedOutputStream(input)
        override val exitStatus = 0
        private val line = StringBuilder()
        private val release = server.attachShared(session, terminal) { pipe.close() }
        init {
            pipe.write(ByteArray(4))
            pipe.write("$ ".toByteArray())
            pipe.flush()
        }
        override val output = object : OutputStream() {
            override fun write(b: Int) {
                when (b) {
                    10, 13 -> {
                        pipe.write("\r\n".toByteArray())
                        if (line.toString() == "exit") {
                            pipe.flush()
                            server.endShared(session, terminal)
                            return
                        }
                        server.setRecent(session, terminal, "$ $line")
                        line.clear()
                        pipe.write("$ ".toByteArray())
                    }
                    127 -> if (line.isNotEmpty()) line.deleteCharAt(line.lastIndex)
                    else -> { line.append(b.toChar()); pipe.write(b) }
                }
            }
            override fun flush() = pipe.flush()
        }
        override fun close() {
            release()
            input.close()
        }
    }

    override fun attach(session: String, instance: String, size: GridSize, diagnostic: OutputStream): TerminalChannel {
        server.setTerminalAttached(session, true)
        return object : TerminalChannel {
            override val input = PipedInputStream(65536)
            private val pipe = PipedOutputStream(input)
            override val exitStatus = -1
            private var yes = true
            private fun display(text: String) {
                pipe.write(text.toByteArray())
                pipe.flush()
            }
            private fun menu() {
                display("\u001b[${(size.rows - 4).coerceAtLeast(1)};1H\u001b[J\u001b[1;36mMock terminal\u001b[0m\r\n\r\nDo you want to proceed?\r\n" +
                    (if (yes) "> 1. Yes\r\n  2. No" else "  1. Yes\r\n> 2. No"))
            }
            init {
                pipe.write(ByteArray(4)) // onAttach has no saved screen
                // Keep a full viewport and history to exercise panning with the IME open.
                repeat(size.rows + 12) { index ->
                    display("\u001b[32m  ok\u001b[0m  check ${index + 1}  expected != null\r\n")
                }
                menu()
            }
            override val output = object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()))
                override fun write(bytes: ByteArray, off: Int, len: Int) {
                    when (val text = String(bytes, off, len, Charsets.UTF_8)) {
                        "\u001b[B", "\u001b[A" -> { yes = !yes; menu() }
                        "\r", "\n" -> display("\r\nSelected: " + (if (yes) "Yes" else "No") + "\r\n")
                        "\u007f" -> display("\b \b")
                        else -> display(text)
                    }
                }
            }
            override fun close() {
                pipe.close()
                input.close()
                server.setTerminalAttached(session, false)
            }
        }
    }
}
