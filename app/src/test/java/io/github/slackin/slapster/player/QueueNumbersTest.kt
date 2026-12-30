package io.github.slackin.slapster.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueNumbersTest {
    private fun numbers(count: Int) = (0 until count).map(QueueNumbers::numberAt)

    /** A new queue, unless places are given that were there before. */
    private fun play(songs: List<String>, places: List<Any> = songs.map { Any() }): List<Long> {
        QueueNumbers.update(places, songs)
        return numbers(songs.size)
    }

    private fun album(name: String, songs: Int) = (1..songs).map { "$name/$it" }

    @Test
    fun `albums don't share numbers, but each keeps its own`() {
        val first = play(album("a", 3))
        val second = play(album("b", 2))
        assertEquals(5, (first + second).toSet().size)
        assertEquals(first, play(album("a", 3)))
        assertEquals(List(3) { QueueNumbers.first(album("a", 3)) + it }, first)
    }

    @Test
    fun `similar lists are far apart, and all numbers fit in an Int`() {
        val lists = (1..300L).map { listOf("song/1", "song/$it") } + (1..300L).map { listOf("song/$it", "song/1", "song/2") } +
            (1..300).map { album("a", it) }
        val ranges = lists.distinct().map { songs -> QueueNumbers.first(songs).let { it - 1 until it + songs.size } }.sortedBy { it.first }
        assertTrue(ranges.zipWithNext().all { (a, b) -> a.last < b.first })
        assertTrue(ranges.first().first > 0 && ranges.last().last < Int.MAX_VALUE)
        assertTrue(QueueNumbers.first(album("a", 100_000)) + 100_000 < Int.MAX_VALUE)
    }

    @Test
    fun `songs keep their number when the queue is edited`() {
        val (a, b, c, d) = List(4) { Any() }
        val (numberA, numberB, numberC) = play(listOf("a", "b", "c"), listOf(a, b, c))
        val edited = play(listOf("c", "a", "d", "a"), listOf(c, a, d, Any()))
        assertEquals(listOf(numberC, numberA), edited.take(2))
        assertEquals(4, edited.toSet().size)
        assertTrue(numberB !in edited || edited.indexOf(numberB) > 1)
    }

    @Test
    fun `numbers lead back to the song, but not those of an earlier queue`() {
        val old = play(album("a", 2))
        val now = play(album("b", 2))
        assertEquals(listOf(0L, 1L), now.map(QueueNumbers::indexOf))
        assertEquals(listOf(-1L, -1L), old.map(QueueNumbers::indexOf))
        assertEquals(-1L, QueueNumbers.indexOf(-1))
        assertEquals(-1L, QueueNumbers.numberAt(2))
        assertEquals(-1L, QueueNumbers.numberAt(-1))
    }

    /** If this fails after updating Media3, look at QueueNumbersFactory in app/build.gradle.kts. */
    @Test
    fun `Media3 still has the methods that the build changes`() {
        fun methods(name: String) = Class.forName("androidx.media3.session.$name", false, javaClass.classLoader)
            .declaredMethods.map { method -> method.name + method.parameterTypes.joinToString(",", "(", ")") { it.name } }
        assertTrue("convertToQueueItemId(int)" in methods("LegacyConversions"))
        assertTrue("onSkipToQueueItem(long)" in methods("MediaSessionLegacyStub"))
    }
}
