package io.github.slackin.slapster.source.nfs

import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.SourceException.Reason
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class NfsSourceTest {
    @Test
    fun `what is written reads back, and broken replies are errors`() {
        val bytes = XdrWriter().int(-2).long(1L shl 40).string("Älbum").opaque(ByteArray(3) { 7 }).int(1).toByteArray()
        assertEquals("everything is padded", 0, bytes.size % 4)
        val reader = XdrReader(ByteBuffer.wrap(bytes))
        assertEquals(-2, reader.int())
        assertEquals(1L shl 40, reader.long())
        assertEquals("Älbum", reader.string())
        assertArrayEquals(ByteArray(3) { 7 }, reader.opaque())
        assertTrue(reader.boolean())
        assertThrows(IOException::class.java) { reader.int() }
        for (size in listOf(-1, 5, Int.MAX_VALUE)) {
            val broken = XdrWriter().int(size).int(0).toByteArray()
            assertThrows(IOException::class.java) { XdrReader(ByteBuffer.wrap(broken)).opaque() }
        }
    }

    @Test
    fun `nothing listening is unreachable`() {
        val source = NfsSource("127.0.0.1", portmapperPort = 1)
        assertEquals(Reason.UNREACHABLE, assertThrows(SourceException::class.java) { source.list() }.reason)
    }

    /**
     * Needs an NFS server on 127.0.0.1 that shares /mnt/Library, with "Ärtist & Co/raw.flac"
     * (3,000,000 bytes, byte n is n % 251) and 1500 files in "Many", and /mnt/locked,
     * which only allows ports below 1024.
     */
    class RealServer {
        private val library = "/mnt/Library"
        private val source = NfsSource("127.0.0.1")

        @Before
        fun findServer() = assumeTrue(System.getenv("SLAPSTER_TEST_NFS") != null)

        private fun failure(action: () -> Unit) = assertThrows(SourceException::class.java) { action() }.reason

        @Test
        fun `lists and reads, also from the middle`() {
            assertEquals(listOf(library, "/mnt/locked"), source.list().map { it.name })
            assertTrue(source.list(library).any { it.name == "Ärtist & Co" && it.isFolder })
            val songs = source.list("$library/Ärtist & Co")
            assertEquals(listOf("Älbum <1>", "raw.flac"), songs.map { it.name })
            assertEquals(3_000_000L, songs[1].sizeBytes)
            val expected = ByteArray(3_000_000) { (it % 251).toByte() }
            assertArrayEquals(expected, source.open(songs[1].id).use { it.readBytes() })
            val rest = source.open(songs[1].id, offset = 2_345_678).use { it.readBytes() }
            assertArrayEquals(expected.copyOfRange(2_345_678, 3_000_000), rest)
            assertEquals(0, source.open(songs[1].id, offset = 3_000_000).use { it.readBytes() }.size)
        }

        @Test
        fun `big folders are complete`() {
            val names = source.list("$library/Many").map { it.name }
            assertEquals(1500, names.size)
            assertEquals(1500, names.toSet().size)
        }

        @Test
        fun `paths work without having been listed`() {
            val size = NfsSource("127.0.0.1").open("$library/Ärtist & Co/raw.flac").use { it.readBytes() }.size
            assertEquals(3_000_000, size)
        }

        @Test
        fun `reports what went wrong`() {
            assertEquals(Reason.NOT_FOUND, failure { source.list("$library/nope") })
            assertEquals(Reason.NOT_FOUND, failure { source.list("/elsewhere") })
            assertEquals(Reason.NOT_FOUND, failure { source.open("$library/nope.flac") })
            assertEquals(Reason.NFS_REFUSED, failure { source.list("/mnt/locked") })
        }

        @Test
        fun `several files at once`() {
            val expected = ByteArray(3_000_000) { (it % 251).toByte() }
            val readers = Executors.newFixedThreadPool(4)
            val id = "$library/Ärtist & Co/raw.flac"
            val results = (1..24).map { readers.submit(Callable { source.open(id).use { it.readBytes() } }) }
            results.forEach { assertArrayEquals(expected, it.get(60, TimeUnit.SECONDS)) }
            readers.shutdown()
        }

        @Test
        fun `carries on after the connection was closed`() {
            source.list(library)
            source.close()
            assertTrue(source.list("$library/Many").isNotEmpty())
        }
    }
}
