package io.github.slackin.slapster.source

import io.github.slackin.slapster.source.SourceException.Reason
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals

internal fun MusicSource.readAll(id: String): ByteArray {
    val result = ByteArrayOutputStream()
    repeat(50) {
        try {
            open(id, result.size().toLong()).use { it.copyTo(result) }
            return result.toByteArray()
        } catch (e: SourceException) {
            assertEquals(Reason.UNREACHABLE, e.reason)
        }
    }
    throw AssertionError("Never finished")
}

/** Passes connections on to [target], cutting all of them again and again. */
internal class DroppingProxy(private val target: Int, private val dropAfterBytes: Int) : Closeable {
    private val listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val sockets = mutableListOf<Socket>()
    private var passed = 0
    var drops = 0
        private set
    val port = listener.localPort

    init {
        thread(isDaemon = true) {
            while (!listener.isClosed) {
                val client = runCatching { listener.accept() }.getOrNull() ?: break
                val server = Socket("127.0.0.1", target)
                synchronized(this) { sockets += listOf(client, server) }
                pass(client, server)
                pass(server, client)
            }
        }
    }

    private fun pass(from: Socket, to: Socket) = thread(isDaemon = true) {
        val buffer = ByteArray(64 * 1024)
        runCatching {
            while (true) {
                val count = from.getInputStream().read(buffer)
                if (count < 0) break
                to.getOutputStream().write(buffer, 0, count)
                countBytes(count)
            }
        }
    }

    @Synchronized
    private fun countBytes(count: Int) {
        passed += count
        if (passed < dropAfterBytes) return
        passed = 0
        drops++
        sockets.forEach { it.close() }
        sockets.clear()
    }

    override fun close() = listener.close()
}
