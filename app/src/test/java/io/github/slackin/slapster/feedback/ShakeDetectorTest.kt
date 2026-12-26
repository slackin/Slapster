package io.github.slackin.slapster.feedback

import org.junit.Assert.assertEquals
import org.junit.Test

class ShakeDetectorTest {
    private val detector = ShakeDetector {}

    /** How many shakes there are in readings of [force] m/s² at these times. */
    private fun shakes(force: Float, vararg timesMs: Long) = timesMs.count { detector.isShake(0f, force, 0f, it) }

    @Test
    fun `three hard jolts in a row are a shake`() {
        assertEquals(0, shakes(30f, 1_000, 1_300))
        assertEquals(1, shakes(-30f, 1_600))
    }

    @Test
    fun `walking or running isn't`() {
        assertEquals(0, shakes(20f, *LongArray(200) { it * 60L }))
    }

    @Test
    fun `neither are single bumps`() {
        // Many readings of the same jolt, and then others much later.
        assertEquals(0, shakes(30f, 0, 20, 40, 60, 2_000, 4_000, 6_000))
    }

    @Test
    fun `shaking on doesn't count again right away`() {
        assertEquals(1, shakes(30f, *LongArray(20) { it * 200L }))
        assertEquals(1, shakes(30f, 10_000, 10_200, 10_400))
    }
}
