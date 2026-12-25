package io.github.slackin.slapster.player

import android.content.ContentUris
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import io.github.slackin.slapster.source.isMusic
import io.github.slackin.slapster.source.isVideo

internal const val SONG = "song/"
internal const val VIDEO = "video/"

fun Song.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(SONG + id)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setArtworkUri(albumArt(albumId))
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build(),
    )
    .build()

fun Video.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(VIDEO + id)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build(),
    )
    .build()

val MediaItem.songId: Long? get() = mediaId.idAfter(SONG)
val MediaItem.videoId: Long? get() = mediaId.idAfter(VIDEO)

val MediaItem.isMusic: Boolean get() = songId != null || serverFile?.entry?.isMusic == true
val MediaItem.isVideo: Boolean get() = videoId != null || serverFile?.entry?.isVideo == true

/**
 * Adds the file to play. Only the ID is trusted, because other apps can send
 * items to the player too, and shouldn't be able to open files through it, or
 * to use the server logins ([isOwnApp]).
 */
fun MediaItem.withFile(isOwnApp: Boolean): MediaItem? {
    val file = songId?.let { ContentUris.withAppendedId(MediaIndex.collectionFor(MediaKind.MUSIC), it) }
        ?: videoId?.let { ContentUris.withAppendedId(MediaIndex.collectionFor(MediaKind.VIDEO), it) }
        ?: serverFile?.takeIf { isOwnApp }?.uri
        ?: return null
    return buildUpon().setUri(file).build()
}

fun albumArt(albumId: Long): Uri =
    ContentUris.withAppendedId("content://media/external/audio/albumart".toUri(), albumId)

private fun String.idAfter(prefix: String): Long? =
    if (startsWith(prefix)) removePrefix(prefix).toLongOrNull() else null
