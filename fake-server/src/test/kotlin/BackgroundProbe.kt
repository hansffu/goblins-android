import io.github.hansffu.goblins.fake.FakeServer
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import kotlinx.coroutines.*

// One loopback client, no authentication or real Host. Feed the ordinary
// FakeServer whole frames just as the in-memory RpcStream does.
fun main() = runBlocking {
    val fake = FakeServer { System.currentTimeMillis().toULong() }.apply { seedOverview(true) }
    ServerSocket(38761, 1, InetAddress.getByName("127.0.0.1")).use { server ->
        println("${Instant.now()} ready")
        server.accept().use { socket ->
            println("${Instant.now()} connected")
            val peer = fake.connect()
            val timer = launch(Dispatchers.Default) {
                delay(100_000)
                println("${Instant.now()} publishing, subscriptions=${fake.subscriptions}")
                fake.askAgain("c3")
                fake.setBlocking("c3", true)
            }
            val writer = launch(Dispatchers.IO) {
                val bytes = ByteArray(65536)
                val out = socket.getOutputStream()
                while (true) {
                    val count = peer.read(bytes, 0, bytes.size)
                    if (count < 0) break
                    out.write(bytes, 0, count)
                    out.flush()
                    println("${Instant.now()} wrote $count bytes")
                }
            }
            try {
                val input = BufferedInputStream(socket.getInputStream())
                while (true) {
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) {
                        val byte = input.read()
                        if (byte < 0) return@runBlocking
                        require(header.length < 256)
                        header.append(byte.toChar())
                    }
                    val length = header.toString().removePrefix("Content-Length: ").trim().toInt()
                    require(length in 1..65536)
                    val body = input.readNBytes(length)
                    println("${Instant.now()} received ${body.size} bytes")
                    peer.write(header.toString().encodeToByteArray() + body)
                }
            } finally {
                timer.cancel()
                peer.close()
                writer.join()
            }
        }
    }
}
