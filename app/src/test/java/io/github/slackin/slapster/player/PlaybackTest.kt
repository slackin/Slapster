package io.github.slackin.slapster.player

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
        MusicLibrary(ids.map { Song(it, "$it", null, null, null, 1, 0, 1000, "") })

    @Test
    fun `a saved queue survives deleted songs`() {
        val saved = SavedQueue(listOf(1, 2, 3, 4), index = 2, positionMs = 500)
        assertEquals(saved, saved.onlyExisting(library(1, 2, 3, 4)))
        assertEquals(SavedQueue(listOf(1, 3), 1, 500), saved.onlyExisting(library(1, 3)))
        assertEquals("the next song, from its start", SavedQueue(listOf(1, 4), 1, 0), saved.onlyExisting(library(1, 4)))
        assertEquals(SavedQueue(listOf(1), 0, 0), saved.onlyExisting(library(1)))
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
