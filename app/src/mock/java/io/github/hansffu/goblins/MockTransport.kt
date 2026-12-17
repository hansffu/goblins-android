package io.github.hansffu.goblins

import io.github.hansffu.goblins.fake.FakeServer
import io.github.hansffu.goblins.protocol.RpcStream
import io.github.hansffu.goblins.sync.*
import java.io.*

internal class MockTransport(private val server: FakeServer) : TerminalTransport, RpcStream by server.connect() {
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
                display("\u001b[H\u001b[2J\u001b[1;36mMock terminal\u001b[0m\r\n\r\nDo you want to proceed?\r\n" +
                    (if (yes) "> 1. Yes\r\n  2. No" else "  1. Yes\r\n> 2. No"))
            }
            init {
                pipe.write(ByteArray(4)) // onAttach has no saved screen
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
