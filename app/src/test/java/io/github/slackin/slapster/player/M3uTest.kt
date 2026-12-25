package io.github.slackin.slapster.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uTest {
    private val card = "/storage/0A1B-2C3D/Music"
    private val paths = listOf(
        "$card/Green Day/Dookie/01 - Burnout.mp3",
        "$card/Green Day/Dookie/02 - Chump.mp3",
        "$card/Norah/Beyoncé.flac",
        "$card/A/01.mp3",
        "$card/B/01.mp3",
        "/storage/emulated/0/Music/phone.mp3",
    )
    private val library = MusicLibrary(
        paths.mapIndexed { i, path -> Song(i + 1L, "T${i + 1}", "Artist", null, null, 1, 0, 61_000, path) },
    )

    private fun ids(text: String, folder: String = "$card/Playlists", bytes: ByteArray = text.toByteArray()) =
        parseM3u(bytes, folder, library).map { it.song?.id }

    @Test
    fun `paths are followed from the playlist's folder`() {
        assertEquals(listOf(1L, 2L), ids("#EXTM3U\r\n01 - Burnout.mp3\r\n\r\n./02 - CHUMP.mp3\r\n", "$card/Green Day/Dookie"))
        assertEquals(listOf(4L), ids("../A/01.mp3"))
        assertEquals(listOf(6L), ids("/storage/emulated/0/Music/phone.mp3"))
        assertEquals(listOf(1L), ids("file:///storage/0A1B-2C3D/Music/Green%20Day/Dookie/01%20-%20Burnout.mp3"))
    }

    @Test
    fun `songs are found after moving, but not guessed`() {
        assertEquals(listOf(2L), ids("C:\\Users\\Sam\\Dookie\\02 - Chump.mp3"))
        assertEquals("the folder decides", listOf(5L), ids("D:/Old/B/01.mp3"))
        assertEquals("could be either", listOf(null), ids("01.mp3"))
        assertEquals(listOf(null, null), ids("gone.mp3\nhttp://radio.example/stream"))
    }

    @Test
    fun `old and new encodings both work`() {
        val line = "../Norah/Beyoncé.flac"
        assertEquals(listOf(3L), ids(line))
        assertEquals(listOf(3L), ids("", bytes = line.toByteArray(charset("windows-1252"))))
        assertEquals(listOf(3L), ids("\uFEFF$line"))
    }

    @Test
    fun `written playlists read back the same, with missing songs kept`() {
        val folder = "$card/Playlists"
        val entries = listOf(3L, 1L, 1L, 6L).map { PlaylistEntry("", library.song(it)) } + PlaylistEntry("../X/gone.mp3", null)
        val text = String(writeM3u(entries, folder))
        assertTrue(text, text.startsWith("#EXTM3U\n#EXTINF:61,Artist - T3\n../Norah/Beyoncé.flac\n"))
        assertTrue(text, "\n/storage/emulated/0/Music/phone.mp3\n../X/gone.mp3\n" in text)
        assertEquals(listOf(3L, 1L, 1L, 6L, null), ids(text))
        assertEquals("$card/A/01.mp3", relativePath("$card/A/01.mp3", null))
    }
}
