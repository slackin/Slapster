package io.github.slackin.slapster.source

import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.source.SourceException.Reason
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class SmbSourceTest {
    @Test
    fun `domain is split from the username`() {
        assertEquals("HOME" to "sam", splitDomain("HOME\\sam"))
        assertEquals(null to "sam", splitDomain("sam"))
    }

    @Test
    fun `stand-ins become the characters they stand for`() =
        assertEquals("AC: Who? é", restoreCharacters("AC\uF03A Who\uF03F é"))

    @Test
    fun `passwords stay out of logs`() =
        assertFalse(Login.Account("sam", "hunter2").toString().contains("hunter2"))

    @Test
    fun `nothing listening is unreachable`() = assertFails(Reason.UNREACHABLE) {
        SmbSource("127.0.0.1", Login.Guest, port = 1).list()
    }

    private fun assertFails(reason: Reason, action: () -> Unit) =
        assertEquals(reason, assertThrows(SourceException::class.java) { action() }.reason)

    /**
     * Needs Samba on 127.0.0.1 with user "sam", password "correct" and a "Music"
     * share holding "Ärtist/Album?/01.flac" (3,000,000 bytes, byte n is n % 251),
     * ".hidden" and "locked/", a folder sam can't open. The share needs the
     * catia module, mapping 0x3f to 0xf03f, to send the "?".
     */
    class RealServer {
        private var port = 0

        @Before
        fun findServer() {
            val setting = System.getenv("SLAPSTER_TEST_SMB_PORT")?.toInt()
            assumeTrue(setting != null)
            port = setting!!
        }

        private fun source(password: String = "correct") =
            SmbSource("127.0.0.1", Login.Account("sam", password), port)

        private fun failure(action: () -> Unit) =
            assertThrows(SourceException::class.java) { action() }.reason

        @Test
        fun `lists and reads`() = source().use { source ->
            assertEquals(listOf("Music"), source.list().map { it.name })
            assertEquals(listOf("locked", "Ärtist"), source.list("Music").map { it.name })
            val album = source.list("Music/Ärtist").single()
            assertEquals("Album?", album.name)
            val song = source.list(album.id).single()
            assertEquals(3_000_000L, song.sizeBytes)
            val expected = ByteArray(3_000_000) { (it % 251).toByte() }
            assertArrayEquals(expected, source.open(song.id).use { it.readBytes() })
            val rest = source.open(song.id, offset = 2_345_678).use { it.readBytes() }
            assertArrayEquals(expected.copyOfRange(2_345_678, 3_000_000), rest)
        }

        @Test
        fun `several reads at once survive dropped connections`() {
            val expected = ByteArray(3_000_000) { (it % 251).toByte() }
            DroppingProxy(port, dropAfterBytes = 7_000_000).use { proxy ->
                SmbSource("127.0.0.1", Login.Account("sam", "correct"), proxy.port).use { source ->
                    val id = source.list(source.list("Music/Ärtist").single().id).single().id
                    val readers = Executors.newFixedThreadPool(4)
                    val results = (1..24).map { readers.submit(Callable { source.readAll(id) }) }
                    results.forEach { assertArrayEquals(expected, it.get(60, TimeUnit.SECONDS)) }
                    readers.shutdown()
                }
                assertTrue("dropped ${proxy.drops}", proxy.drops >= 5)
            }
        }

        private fun MusicSource.readAll(id: String): ByteArray {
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
        private class DroppingProxy(private val target: Int, private val dropAfterBytes: Int) : Closeable {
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

        @Test
        fun `reports what went wrong`() {
            assertEquals(Reason.WRONG_LOGIN, failure { source("wrong").use { it.list() } })
            source().use { source ->
                assertEquals(Reason.NOT_FOUND, failure { source.list("Music/nope") })
                assertEquals(Reason.NOT_FOUND, failure { source.list("NoShare/x") })
                assertEquals(Reason.NOT_FOUND, failure { source.open("Music/nope.flac") })
                assertEquals(Reason.ACCESS_DENIED, failure { source.list("Music/locked") })
            }
        }
    }
}
