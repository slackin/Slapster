package io.github.slackin.slapster.player

import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.ui.formatTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTest {
    @Test
    fun `shuffle plays every song once, starting with the chosen one`() {
        repeat(50) {
            val order = StartFirstShuffle(20, 7)
            val played = generateSequence(order.firstIndex) { i -> order.getNextIndex(i).takeIf { it >= 0 } }.toList()
            assertEquals(7, played.first())
            assertEquals((0 until 20).toSet(), played.toSet())
            assertEquals(20, played.size)
        }
        assertEquals(setOf(0, 1, 2), shuffled(3, -1).toSet())
        assertEquals(0, shuffled(0, 0).size)
    }

    @Test
    fun `setting a new queue starts its shuffle at the chosen song`() {
        val order = StartFirstShuffle().cloneAndSet(10, 4)
        assertEquals(4, order.firstIndex)
        assertEquals(12, order.cloneAndInsert(10, 2).length)
        assertEquals(9, order.cloneAndRemove(0, 1).length)
    }

    private fun library(vararg ids: Long) =
        MusicLibrary(ids.map { Song(it, "$it", null, null, null, 1, 0, 1000, "/storage/x/$it.mp3") })

    private fun queue(vararg songs: Long, index: Int = 0, positionMs: Long = 0) =
        SavedQueue(songs.map { "song/$it" }, index, positionMs)

    @Test
    fun `songs on servers have IDs that say where they are`() {
        val file = ServerFile(
            Server(Protocol.SMB, "10.0.0.2", "NAS"),
            SourceEntry("Music/Ärtist/1 \"x\"?.flac", "1 \"x\"?.flac", isFolder = false, sizeBytes = 5),
        )
        assertEquals(file, serverFileOf(file.mediaId))
        assertNull(serverFileOf("server/{}"))
        assertNull(serverFileOf("song/1"))
        val saved = SavedQueue(listOf("song/9", file.mediaId), 1, 700)
        assertEquals(SavedQueue(listOf(file.mediaId), 0, 700), saved.onlyExisting(library(1)))
    }

    @Test
    fun `a saved queue survives deleted songs`() {
        val saved = queue(1, 2, 3, 4, index = 2, positionMs = 500)
        assertEquals(saved, saved.onlyExisting(library(1, 2, 3, 4)))
        assertEquals(queue(1, 3, index = 1, positionMs = 500), saved.onlyExisting(library(1, 3)))
        assertEquals("the next song, from its start", queue(1, 4, index = 1), saved.onlyExisting(library(1, 4)))
        assertEquals(queue(1), saved.onlyExisting(library(1)))
        assertNull(saved.onlyExisting(library(9)))
    }

    @Test
    fun `a video counts as watched near its end`() {
        val film = 2 * 60 * 60 * 1000L
        assertFalse(isWatched(film / 2, film))
        assertTrue(isWatched((film * 0.96).toLong(), film))
        assertFalse(isWatched(5_000, 30_000))
        assertTrue(isWatched(29_000, 30_000))
        assertFalse(isWatched(1_000, 0))
    }

    @Test
    fun `times are readable`() {
        assertEquals("0:07", formatTime(7_999))
        assertEquals("12:34", formatTime(754_000))
        assertEquals("2:40:15", formatTime(9_615_872))
    }
}
