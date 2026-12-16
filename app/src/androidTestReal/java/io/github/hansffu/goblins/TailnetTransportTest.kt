package io.github.hansffu.goblins

import androidx.test.platform.app.InstrumentationRegistry
import android.database.sqlite.SQLiteDatabase
import com.klethron.tsnet.TailnetNode
import java.net.*
import java.nio.channels.SocketChannel
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class TailnetTransportTest {
    @Test fun nativeNodeStartsWithIsolatedState() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SQLiteDatabase.create(null).use { db ->
            val store = NodeStore(db)
            store.write("test", byteArrayOf(7))
            assertArrayEquals(byteArrayOf(7), NodeStore(db).read("test"))
            store.write("test", null)
            assertNull(store.read("test"))
            TailnetNode.start(context, store, "goblins-test").use {
                var snapshot = it.awaitStatus(null, Duration.ofSeconds(5))
                assertNotNull(snapshot)
                // Optional online check. Never open, print or persist a login URL.
                if (InstrumentationRegistry.getArguments().getString("checkLogin") == "true") {
                    val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
                    while (snapshot.loginUrl() == null && System.nanoTime() < deadline)
                        snapshot = it.awaitStatus(snapshot, Duration.ofSeconds(2))
                    assertTrue("No browser sign-in URL received", snapshot.loginUrl() != null)
                }
            }
        }
    }

    @Test fun sshCanWriteWhileWaitingForInputAndStillTimeOut() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val channel = SocketChannel.open(server.localSocketAddress)
            TailnetStreams(channel).use { streams ->
                server.accept().use { remote ->
                    channel.socket().soTimeout = 5000
                    remote.soTimeout = 2000
                    val read = FutureTask { streams.input.read() }
                    Thread(read).start()
                    streams.output.write(23)
                    assertEquals(23, remote.getInputStream().read())
                    remote.getOutputStream().write(42)
                    assertEquals(42, read.get(2, TimeUnit.SECONDS))
                    channel.socket().soTimeout = 100
                    assertTrue(runCatching { streams.input.read() }.exceptionOrNull() is SocketTimeoutException)
                    channel.socket().soTimeout = 0
                    val pending = FutureTask { runCatching { streams.input.read() }.isFailure }
                    Thread(pending).start()
                    streams.close()
                    assertTrue(pending.get(2, TimeUnit.SECONDS))
                }
            }
        }
    }
}
