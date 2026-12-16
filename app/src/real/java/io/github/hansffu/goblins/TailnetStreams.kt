package io.github.hansffu.goblins

import java.io.*
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.*

// Android's channel-backed socket streams share a blocking lock. SSH must be
// able to send while its reader waits, including during keepalive timeouts.
internal class TailnetStreams(private val channel: SocketChannel) : Closeable {
    private val reader = Selector.open()
    private val writer = Selector.open()

    init {
        try {
            channel.configureBlocking(false)
            channel.register(reader, SelectionKey.OP_READ)
            channel.register(writer, SelectionKey.OP_WRITE)
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    private fun Selector.await(timeout: Int = 0) {
        if (!channel.isOpen || Thread.currentThread().isInterrupted) throw ClosedChannelException()
        try {
            val ready = select(timeout.toLong())
            selectedKeys().clear()
            if (ready == 0 && timeout > 0) throw SocketTimeoutException()
        } catch (_: ClosedSelectorException) {
            throw ClosedChannelException()
        }
    }

    val input = object : InputStream() {
        override fun read(): Int {
            val byte = ByteArray(1)
            return if (read(byte) < 0) -1 else byte[0].toInt() and 255
        }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            val buffer = ByteBuffer.wrap(bytes, offset, length)
            if (length == 0) return 0
            while (true) {
                val count = channel.read(buffer)
                if (count != 0) return count
                reader.await(channel.socket().soTimeout)
            }
        }
        override fun close() = this@TailnetStreams.close()
    }

    val output = object : OutputStream() {
        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()))
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            val buffer = ByteBuffer.wrap(bytes, offset, length)
            while (buffer.hasRemaining()) {
                if (channel.write(buffer) == 0) writer.await()
            }
        }
        override fun close() = this@TailnetStreams.close()
    }

    override fun close() {
        channel.close()
        reader.close()
        writer.close()
    }
}
