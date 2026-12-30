package io.github.slackin.slapster.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueNumbersTest {
    private fun numbers(count: Int) = (0 until count).map(QueueNumbers::numberAt)

    private fun play(vararg items: Any): List<Long> {
        QueueNumbers.update(items.toList())
        return numbers(items.size)
    }

    @Test
    fun `no two queues share a number`() {
        val first = play(Any(), Any(), Any())
        val second = play(Any(), Any())
        assertEquals(5, (first + second).toSet().size)
        assertTrue((first + second).all { it > 0 })
    }

    @Test
    fun `songs keep their number when the queue is edited`() {
        val (a, b, c, d) = listOf("a", "b", "c", "d")
        val (numberA, numberB, numberC) = play(a, b, c)
        val edited = play(c, a, d)
        assertEquals(listOf(numberC, numberA), edited.take(2))
        assertTrue(edited[2] !in listOf(numberA, numberB, numberC))
    }

    @Test
    fun `numbers lead back to the song, but not those of an earlier queue`() {
        val old = play(Any(), Any())
        val now = play(Any(), Any())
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
