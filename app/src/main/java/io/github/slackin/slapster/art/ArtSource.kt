package io.github.slackin.slapster.art

import io.github.slackin.slapster.player.Album
import io.github.slackin.slapster.player.AlbumArtist
import io.github.slackin.slapster.player.MediaKind
import io.github.slackin.slapster.player.MusicLibrary
import io.github.slackin.slapster.player.Song
import io.github.slackin.slapster.player.Video

/**
 * Where to look for a picture: in or next to the [files] with these IDs, until one
 * has it, and otherwise under these keys in [CoverStore].
 */
data class ArtSource(val kind: MediaKind, val files: List<Long>, val covers: List<String> = emptyList())

val Video.art get() = ArtSource(MediaKind.VIDEO, listOf(id))

/** The first song that has a picture lends it to the album. */
val Album.art
    get() = ArtSource(
        MediaKind.MUSIC,
        songs.map { it.id },
        listOf(coverKey) + if (isLoose) songs.map { it.coverKey } else emptyList(),
    )

/** The song's own picture, or otherwise that of its album. */
fun MusicLibrary.artOf(song: Song): ArtSource {
    val album = albumOf(song) ?: return ArtSource(MediaKind.MUSIC, listOf(song.id))
    // Loose songs in a folder have nothing to do with each other.
    if (album.isLoose) return ArtSource(MediaKind.MUSIC, listOf(song.id), listOf(song.coverKey, album.coverKey))
    return ArtSource(MediaKind.MUSIC, listOf(song.id) + (album.songs - song).map { it.id }, listOf(album.coverKey))
}

/** By name, so that covers stay with albums that are moved. */
val Album.coverKey: String
    get() = "album\n${(artist as? AlbumArtist.Named)?.name.orEmpty().lowercase()}\n${name.orEmpty().lowercase()}"

val Song.coverKey: String
    get() = "song\n${artist.orEmpty().lowercase()}\n${title.lowercase()}"
