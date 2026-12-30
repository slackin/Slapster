package io.github.slackin.slapster.player

/**
 * Numbers for the songs in the queue and in the lists that cars browse, see [MusicTree].
 *
 * Cars find the playing song in their lists by its number, but Media3 counts from 0 in every
 * queue. So a BMW kept showing the first album, with the wrong song marked. Some phones don't
 * even tell a car about a new song if its number is the same as before.
 *
 * Media3 has no setting for this. `app/build.gradle.kts` changes the two places in it that
 * deal with these numbers, so that they ask here.
 */
object QueueNumbers {
    private var known = emptyMap<Any, Long>()

    @Volatile
    private var numbers = LongArray(0)

    /**
     * The number of the first of these songs, given by their media IDs. The others follow. It
     * depends on nothing else, so it's the same in a folder and in the queue, and after a
     * restart, and lists with other songs get others. Leaves room for one before it.
     */
    fun first(songs: List<String>): Long {
        // Mixed well, as hash codes of similar lists are close to each other (from MurmurHash3).
        var hash = songs.hashCode()
        hash = (hash xor (hash ushr 16)) * -0x7a143595
        hash = (hash xor (hash ushr 13)) * -0x3d4d51cb
        hash = hash xor (hash ushr 16)
        // Bluetooth on some phones only takes positive ones that fit in an Int.
        return 2 + (hash.toLong() and 0xFFFFFFFF) % (Int.MAX_VALUE - songs.size - 2)
    }

    /**
     * To be called before Media3 deals with a changed queue. [places] stand for the places in
     * the queue, so that a song keeps its number when others are added or moved.
     */
    fun update(places: List<Any>, songs: List<String>) {
        val before = known.filterKeys(places.toSet()::contains)
        val taken = before.values.toMutableSet()
        val first = first(songs)
        known = places.withIndex().associate { (index, place) ->
            place to (before[place] ?: generateSequence(first + index) { it + 1 }.first(taken::add))
        }
        numbers = LongArray(places.size) { known.getValue(places[it]) }
    }

    /** -1, which stands for none, if there is no such song. */
    @JvmStatic
    fun numberAt(index: Int): Long = numbers.getOrElse(index) { -1 }

    /** -1 if the number is from an earlier queue. */
    @JvmStatic
    fun indexOf(number: Long): Long = numbers.indexOf(number).toLong()
}
