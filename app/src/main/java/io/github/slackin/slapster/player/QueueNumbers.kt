package io.github.slackin.slapster.player

import kotlin.random.Random

/**
 * Numbers for the songs in the queue, which Bluetooth passes on to cars.
 *
 * Media3 counts from 0 in every queue. Bluetooth promises cars that a number always means the
 * same song, so they kept showing the first album. Some phones don't even tell a car about a
 * new song if its number is the same, such as the first one of another album.
 *
 * Media3 has no setting for this. `app/build.gradle.kts` changes the two places in it that
 * deal with these numbers, so that they ask here.
 */
object QueueNumbers {
    /** Doesn't begin at the same number after a restart either, as cars remember them. */
    private var next = Random.nextLong(1, 1L shl 30)
    private var known = emptyMap<Any, Long>()

    @Volatile
    private var numbers = LongArray(0)

    /**
     * To be called before Media3 deals with a changed queue. [items] stand for the places in the
     * queue, so that a song keeps its number when others are added or moved.
     */
    fun update(items: List<Any>) {
        known = items.associateWith { known[it] ?: next++ }
        numbers = LongArray(items.size) { known.getValue(items[it]) }
    }

    /** -1, which stands for none, if there is no such song. */
    @JvmStatic
    fun numberAt(index: Int): Long = numbers.getOrElse(index) { -1 }

    /** -1 if the number is from an earlier queue. */
    @JvmStatic
    fun indexOf(number: Long): Long = numbers.indexOf(number).toLong()
}
