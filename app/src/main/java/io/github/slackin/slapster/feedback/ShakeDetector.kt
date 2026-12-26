package io.github.slackin.slapster.feedback

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

/** Resting is 1 g, and running with the device in a hand stays below this. */
private const val JOLT_G = 2.6f
private const val JOLTS_NEEDED = 3
private const val WINDOW_MS = 1_200L

/** Readings closer together than this are of the same jolt. */
private const val MIN_GAP_MS = 120L
private const val PAUSE_MS = 4_000L

/**
 * Notices when the device is shaken on purpose, which is several hard jolts in a
 * row. A single bump, such as putting it down, isn't enough.
 */
class ShakeDetector(private val onShake: () -> Unit) : SensorEventListener {
    private val jolts = ArrayDeque<Long>()
    private var pausedUntil = Long.MIN_VALUE

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = event.values
        if (isShake(x, y, z, event.timestamp / 1_000_000)) onShake()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** Takes one reading, in m/s². True if it completes a shake. */
    internal fun isShake(x: Float, y: Float, z: Float, timeMs: Long): Boolean {
        val force = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
        if (timeMs < pausedUntil || force < JOLT_G) return false
        if (jolts.isNotEmpty() && timeMs - jolts.last() < MIN_GAP_MS) return false
        jolts += timeMs
        while (timeMs - jolts.first() > WINDOW_MS) jolts.removeFirst()
        if (jolts.size < JOLTS_NEEDED) return false
        jolts.clear()
        pausedUntil = timeMs + PAUSE_MS
        return true
    }
}
