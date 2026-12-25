package io.github.slackin.slapster.player

import android.content.Context
import androidx.core.content.edit

data class SavedQueue(val songIds: List<Long>, val index: Int, val positionMs: Long)

private const val SONGS = "songs"
private const val INDEX = "index"
private const val POSITION = "position"

/** Close enough to the end to count as watched. */
private const val ENDING_MS = 60_000L
private const val ENDING_FRACTION = 0.95

/** Remembers the music queue, and how far each video was watched. */
class PlaybackMemory(context: Context) {
    private val queue = context.getSharedPreferences("music-queue", Context.MODE_PRIVATE)
    private val videos = context.getSharedPreferences("video-positions", Context.MODE_PRIVATE)

    fun saveQueue(saved: SavedQueue) = queue.edit {
        putString(SONGS, saved.songIds.joinToString(","))
        putInt(INDEX, saved.index)
        putLong(POSITION, saved.positionMs)
    }

    fun loadQueue(): SavedQueue? {
        val ids = queue.getString(SONGS, null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()
        if (ids.isEmpty()) return null
        return SavedQueue(ids, queue.getInt(INDEX, 0).coerceIn(ids.indices), queue.getLong(POSITION, 0))
    }

    fun saveVideoPosition(id: Long, positionMs: Long, durationMs: Long) = videos.edit {
        if (isWatched(positionMs, durationMs)) remove(id.toString()) else putLong(id.toString(), positionMs)
    }

    fun videoPosition(id: Long): Long = videos.getLong(id.toString(), 0)
}

internal fun isWatched(positionMs: Long, durationMs: Long): Boolean =
    durationMs > 0 && (positionMs >= durationMs * ENDING_FRACTION || durationMs - positionMs < minOf(ENDING_MS, durationMs / 10))

/** Drops songs that have since been deleted, keeping the place in the queue. */
internal fun SavedQueue.onlyExisting(library: MusicLibrary): SavedQueue? {
    val songs = songIds.mapNotNull(library::song)
    if (songs.isEmpty()) return null
    val current = songIds[index]
    val newIndex = songIds.take(index).count { library.song(it) != null }.coerceAtMost(songs.lastIndex)
    return SavedQueue(songs.map { it.id }, newIndex, if (songs[newIndex].id == current) positionMs else 0)
}
