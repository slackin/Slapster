package io.github.slackin.slapster.source

import io.github.slackin.slapster.source.SourceException.Reason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class DlnaSourceTest {
    @Test
    fun `file names are made from what the server says`() {
        assertEquals("03 - She.mp3", fileName("She", 3, "audio/mpeg", "http://x/MediaItems/7.mp3"))
        assertEquals("She.flac", fileName("She.flac", null, "audio/x-flac", "http://x/7"))
        assertEquals("Film.mkv", fileName("Film", 1, "video/x-matroska", "http://x/7"))
        assertEquals("Odd.dsf", fileName("Odd", 0, "audio/unknown", "http://x/a/7.DSF?y=1.z"))
        assertEquals("What", fileName("What", null, "", "http://x/7"))
    }

    @Test
    fun `equal titles get different names`() {
        val names = listOf("Intro.mp3", "Intro.mp3", "intro.mp3", "Other", "Other").mapIndexed { i, name ->
            SourceEntry("$i", name, isFolder = '.' !in name)
        }
        assertEquals(
            listOf("Intro.mp3", "Intro (2).mp3", "intro (3).mp3", "Other", "Other (2)"),
            withDifferentNames(names).map { it.name },
        )
    }

    private fun failure(action: () -> Unit) = assertThrows(SourceException::class.java) { action() }.reason

    @Test
    fun `other machines are never contacted`() {
        // This would take seconds to fail if it did try the other one.
        val start = System.nanoTime()
        assertEquals(Reason.UNREACHABLE, failure { DlnaSource("127.0.0.1", "http://192.0.2.1:1/x.xml").list() })
        assertTrue(System.nanoTime() - start < 2_000_000_000)
        assertEquals(Reason.SERVER_ERROR, failure { DlnaSource("127.0.0.1", "file:///etc/passwd").list() })
        assertEquals(Reason.UNREACHABLE, failure { DlnaSource("127.0.0.1", "http://127.0.0.1:1/x.xml").list() })
    }

    /**
     * Needs MiniDLNA on 127.0.0.1 with a folder "Ärtist & Co" that has "Älbum <1>"
     * in it, with four tagged FLAC files.
     */
    class RealServer {
        private lateinit var source: DlnaSource

        @Before
        fun findServer() {
            val port = System.getenv("SLAPSTER_TEST_DLNA_PORT")
            assumeTrue(port != null)
            source = DlnaSource("127.0.0.1", "http://127.0.0.1:$port/rootDesc.xml")
        }

        private fun open(vararg names: String): SourceEntry = names.fold(SourceEntry("0", "", true)) { folder, name ->
            source.list(folder.id).firstOrNull { it.name == name } ?: throw AssertionError("$name not in ${source.list(folder.id)}")
        }

        @Test
        fun `browses and reads, also from the middle`() {
            assertTrue(source.list().any { it.name == "Browse Folders" && it.isFolder })
            val songs = source.list(open("Browse Folders", "Ärtist & Co", "Älbum <1>").id)
            assertEquals(listOf("01 - First 1.flac", "02 - First 2.flac"), songs.map { it.name }.take(2))
            val content = source.open(songs[0].id).use { it.readBytes() }
            assertEquals(songs[0].sizeBytes, content.size.toLong())
            assertEquals("fLaC", content.copyOf(4).decodeToString())
            val rest = source.open(songs[0].id, offset = 5_000).use { it.readBytes() }
            assertArrayEquals(content.copyOfRange(5_000, content.size), rest)
        }

        @Test
        fun `files open without having been listed, and missing ones are reported`() {
            val song = open("Browse Folders", "Ärtist & Co", "Älbum <1>", "01 - First 1.flac")
            val another = DlnaSource("127.0.0.1", "http://127.0.0.1:${System.getenv("SLAPSTER_TEST_DLNA_PORT")}/rootDesc.xml")
            assertEquals(song.sizeBytes, another.open(song.id).use { it.readBytes() }.size.toLong())
            assertEquals(Reason.NOT_FOUND, assertThrows(SourceException::class.java) { source.list("64\$999") }.reason)
            assertEquals(Reason.NOT_FOUND, assertThrows(SourceException::class.java) { source.open("64\$999") }.reason)
        }
    }
}
