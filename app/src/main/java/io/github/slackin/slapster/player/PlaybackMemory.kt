package io.github.slackin.slapster.player

import android.content.Context
import androidx.core.content.edit
import androidx.media3.common.MediaItem

/** [mediaIds] are of songs on the device and on servers. */
data class SavedQueue(val mediaIds: List<String>, val index: Int, val positionMs: Long)

private const val ITEMS = "items"

/** Numbers of songs on the device, from before songs on servers could be played. */
private const val OLD_SONGS = "songs"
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
        putString(ITEMS, saved.mediaIds.joinToString("\n"))
        remove(OLD_SONGS)
        putInt(INDEX, saved.index)
        putLong(POSITION, saved.positionMs)
    }

    fun loadQueue(): SavedQueue? {
        val ids = queue.getString(ITEMS, null)?.lines()
            ?: queue.getString(OLD_SONGS, null)?.split(',')?.map { SONG + it }.orEmpty()
        if (ids.isEmpty()) return null
        return SavedQueue(ids, queue.getInt(INDEX, 0).coerceIn(ids.indices), queue.getLong(POSITION, 0))
    }

    fun saveVideoPosition(mediaId: String, positionMs: Long, durationMs: Long) = videos.edit {
        val key = mediaId.removePrefix(VIDEO)
        if (isWatched(positionMs, durationMs)) remove(key) else putLong(key, positionMs)
    }

    fun videoPosition(mediaId: String): Long = videos.getLong(mediaId.removePrefix(VIDEO), 0)
}

internal fun isWatched(positionMs: Long, durationMs: Long): Boolean =
    durationMs > 0 && (positionMs >= durationMs * ENDING_FRACTION || durationMs - positionMs < minOf(ENDING_MS, durationMs / 10))

/** Drops songs that have since been deleted from the device, keeping the place in the queue. */
internal fun SavedQueue.onlyExisting(library: MusicLibrary): SavedQueue? {
    val exists = mediaIds.map { id ->
        if (id.startsWith(SONG)) id.removePrefix(SONG).toLongOrNull()?.let(library::song) != null else serverFileOf(id) != null
    }
    val existing = mediaIds.filterIndexed { i, _ -> exists[i] }
    if (existing.isEmpty()) return null
    val newIndex = exists.take(index).count { it }.coerceAtMost(existing.lastIndex)
    return SavedQueue(existing, newIndex, if (exists[index]) positionMs else 0)
}

internal fun SavedQueue.toMediaItems(library: MusicLibrary): List<MediaItem> = mediaIds.mapNotNull { id ->
    serverFileOf(id)?.toMediaItem() ?: library.song(id.removePrefix(SONG).toLongOrNull() ?: -1)?.toMediaItem()
}
