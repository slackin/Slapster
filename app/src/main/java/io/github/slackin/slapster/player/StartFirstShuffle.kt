@file:OptIn(UnstableApi::class)

package io.github.slackin.slapster.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import kotlin.random.Random

/**
 * Shuffles so that the song playback starts with comes first. Media3's own order
 * starts somewhere in the middle, and never plays what came before.
 */
class StartFirstShuffle private constructor(private val order: ShuffleOrder) : ShuffleOrder {
    constructor() : this(DefaultShuffleOrder(0))

    constructor(count: Int, first: Int) : this(DefaultShuffleOrder(shuffled(count, first), Random.nextLong()))

    override fun getLength() = order.length
    override fun getNextIndex(index: Int) = order.getNextIndex(index)
    override fun getPreviousIndex(index: Int) = order.getPreviousIndex(index)
    override fun getLastIndex() = order.lastIndex
    override fun getFirstIndex() = order.firstIndex

    override fun cloneAndSet(insertionCount: Int, startIndex: Int) = StartFirstShuffle(insertionCount, startIndex)

    override fun cloneAndInsert(insertionIndex: Int, insertionCount: Int) =
        StartFirstShuffle(order.cloneAndInsert(insertionIndex, insertionCount))

    override fun cloneAndMove(indexFrom: Int, indexToExclusive: Int, newIndexFrom: Int) =
        StartFirstShuffle(order.cloneAndMove(indexFrom, indexToExclusive, newIndexFrom))

    override fun cloneAndRemove(indexFrom: Int, indexToExclusive: Int) =
        StartFirstShuffle(order.cloneAndRemove(indexFrom, indexToExclusive))

    override fun cloneAndClear() = StartFirstShuffle(order.cloneAndClear())
}

/** [first] can be out of range when there is no particular one to start with. */
internal fun shuffled(count: Int, first: Int): IntArray {
    val others = (0 until count).filter { it != first }.shuffled()
    return (listOf(first).filter { it in 0 until count } + others).toIntArray()
}
