package io.github.slackin.slapster.player

import androidx.annotation.StringRes
import io.github.slackin.slapster.R
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Longer lists are split up. Media3 cuts off what doesn't fit in 256 KB, which is
 * about 500 songs, and nobody wants to turn a knob that long either.
 */
private const val MAX_ENTRIES = 150

/** An entry in a [MusicTree]: a folder, or something to play. */
data class TreeEntry(
    val id: String,
    val title: String,
    /** Null for folders, and for the entry that shuffles a list. */
    val song: Song? = null,
    val isFolder: Boolean = false,
)

/** What to play after something in a [MusicTree] was chosen. */
data class Selection(val songs: List<Song>, val startAt: Int, val isShuffled: Boolean)

/**
 * The music on the device as folders, for cars and other devices that browse it
 * over Bluetooth. Those only show titles, and can't play a folder itself.
 *
 * Every ID says which list it is about, so that choosing a song also plays the
 * rest of its album, playlist or folder. What can be played also has the number it will have
 * in the queue, see [QueueNumbers]. Qualcomm's Bluetooth takes that from the ID, if it's the
 * third part between commas, and other phones don't mind it.
 *
 * A BMW marks the song in the queue that has the same place as the one that was picked in a folder.
 * So songs come first in every list, and what else there is goes below them.
 *
 * Qualcomm's Bluetooth also takes the names of the folders that the car is in from their IDs, by splitting them at
 * slashes. If that gives fewer names than there are folders, it crashes, which turns Bluetooth
 * off for a moment. So the IDs have no slashes, and then it uses the fifth part between commas.
 */
class MusicTree(
    private val music: MusicLibrary,
    /** Called once, when they are first needed, because it can take a while. */
    loadPlaylists: () -> List<Playlist>,
    private val text: (id: Int) -> String,
) {
    private class Node(val title: String, val folders: List<TreeEntry>, val songs: List<Song>, val toShuffle: List<Song> = songs)

    private val artists = music.artists.associateBy { keyOf(it.artist) }
    private val albums = music.albums.associateBy { it.id }
    private val folders = MusicFolder.of(music.folders)
    val playlists: List<Playlist> by lazy(loadPlaylists)

    /** What's in a folder, or null if there is no such folder any more. */
    fun children(id: String): List<TreeEntry>? {
        if (id == ROOT) return top(text)
        val parts = partsOf(id) ?: return null
        val node = node(parts) ?: return null
        val list = parts.take(2).toTypedArray()
        val count = node.songs.size + node.folders.size
        val start = parts.getOrNull(2)?.let { part -> part.toIntOrNull()?.takeIf { it in 0 until count } ?: return null } ?: 0
        val queue = node.songs.startingAt(start)
        val first = QueueNumbers.first(queue.map(Song::mediaId))
        val songs = node.songs.drop(start).mapIndexed { place, song ->
            TreeEntry(idOf(PLAY, *list, song.id.toString(), (start + place).toString()).withNumber(first + place), song.title, song)
        }
        val entries = (songs + node.folders.drop((start - node.songs.size).coerceAtLeast(0))).take(MAX_ENTRIES)
        if (parts.size > 2) return entries

        val shuffleId = idOf(SHUFFLE, *list).withNumber(QueueNumbers.first(node.toShuffle.map(Song::mediaId)) - 1)
        val shuffle = TreeEntry(shuffleId, text(R.string.shuffle)).takeIf { node.toShuffle.size > 1 }
        if (count > MAX_ENTRIES) {
            val titles = node.songs.map { it.title } + node.folders.map { it.title }
            return listOfNotNull(shuffle) + titles.chunked(MAX_ENTRIES).mapIndexed { index, part ->
                folderEntry("${short(part.first())} – ${short(part.last())}", *list, (index * MAX_ENTRIES).toString())
            }
        }
        return if (songs.isEmpty()) listOfNotNull(shuffle) + entries else entries + listOfNotNull(shuffle)
    }

    /** A part of a long list also starts the queue, see [MusicTree]. */
    private fun List<Song>.startingAt(place: Int) = if (place in 1 until size) drop(place) + take(place) else this

    /** The folder itself, or null if there is no such folder any more. */
    fun folder(id: String): TreeEntry? {
        if (id == ROOT) return TreeEntry(ROOT, text(R.string.app_name), isFolder = true)
        return partsOf(id)?.let(::node)?.let { TreeEntry(id, it.title, isFolder = true) }
    }

    /** What to play for an entry that isn't a folder. */
    fun select(id: String): Selection? {
        val parts = partsOf(id) ?: return null
        val node = node(parts.drop(1).take(2)) ?: return null
        if (parts.first() == SHUFFLE) {
            return node.toShuffle.takeIf { it.isNotEmpty() }?.let { Selection(it, it.indices.random(), isShuffled = true) }
        }
        if (parts.first() != PLAY || parts.size != 5) return null
        val songId = parts[3].toLongOrNull()
        val index = parts[4].toIntOrNull()
        // The list may have changed since the car read it. A playlist can have a song twice.
        val place = index?.takeIf { node.songs.getOrNull(it)?.id == songId } ?: node.songs.indexOfFirst { it.id == songId }
        if (place < 0) return null
        val part = if (node.songs.size + node.folders.size > MAX_ENTRIES) place / MAX_ENTRIES * MAX_ENTRIES else 0
        return Selection(node.songs.startingAt(part), place - part, isShuffled = false)
    }

    private fun node(parts: List<String>): Node? {
        val key = parts.getOrNull(1).orEmpty()
        return when (parts.firstOrNull()) {
            PLAYLISTS -> Node(
                text(R.string.playlists),
                playlists.map { folderEntry(it.name, PLAYLIST, it.id) },
                emptyList(),
            )
            ARTISTS -> Node(
                text(R.string.artists),
                artists.map { (key, artist) -> folderEntry(nameOf(artist.artist), ARTIST, key) },
                emptyList(),
            )
            ALBUMS -> Node(
                text(R.string.albums),
                music.albums.map { folderEntry("${nameOf(it)} – ${nameOf(it.artist)}", ALBUM, it.id) },
                emptyList(),
            )
            SONGS -> Node(text(R.string.songs), emptyList(), music.songs)
            FOLDERS -> node(folders)
            PLAYLIST -> playlists.firstOrNull { it.id == key }?.let { Node(it.name, emptyList(), it.songs) }
            ALBUM -> albums[key]?.let { Node(nameOf(it), emptyList(), it.songs) }
            ARTIST -> artists[key]?.let { artist ->
                val single = artist.albums.singleOrNull()
                val all = folderEntry(text(R.string.all_songs), ARTIST_SONGS, key)
                val albums = artist.albums.map { folderEntry(nameOf(it), ALBUM, it.id) }
                // One album doesn't need a folder of its own.
                Node(nameOf(artist.artist), if (single == null) listOf(all) + albums else emptyList(), single?.songs.orEmpty(), artist.songs)
            }
            ARTIST_SONGS -> artists[key]?.let { Node(text(R.string.all_songs), emptyList(), it.songs) }
            FOLDER -> folders.at(key)?.let(::node)
            else -> null
        }
    }

    private fun node(folder: MusicFolder) = Node(
        folder.name.ifEmpty { text(R.string.folders) },
        folder.folders.map { folderEntry(it.name, FOLDER, it.path) },
        folder.songs,
        folder.allSongs,
    )

    private fun nameOf(album: Album) = album.name ?: text(R.string.unknown_album)

    private fun nameOf(artist: AlbumArtist) = when (artist) {
        is AlbumArtist.Named -> artist.name
        AlbumArtist.Various -> text(R.string.various_artists)
        AlbumArtist.Unknown -> text(R.string.unknown_artist)
    }

    companion object {
        const val ROOT = "library"

        private const val PLAYLISTS = "playlists"
        private const val ARTISTS = "artists"
        private const val ALBUMS = "albums"
        private const val SONGS = "songs"
        private const val FOLDERS = "folders"
        private const val PLAYLIST = "playlist"
        private const val ARTIST = "artist"
        private const val ARTIST_SONGS = "artist-songs"
        private const val ALBUM = "album"
        private const val FOLDER = "folder"
        private const val PLAY = "play"
        private const val SHUFFLE = "shuffle"

        /**
         * The first level never changes, and is known without reading any music.
         * Android only offers apps to a car if this has something in it at once.
         */
        fun top(text: (id: Int) -> String): List<TreeEntry> {
            fun entry(kind: String, @StringRes title: Int) = folderEntry(text(title), kind, "")
            return listOf(
                entry(PLAYLISTS, R.string.playlists),
                entry(ARTISTS, R.string.artists),
                entry(ALBUMS, R.string.albums),
                entry(SONGS, R.string.songs),
                entry(FOLDERS, R.string.folders),
            )
        }

        /** Whether an ID is from here, and not of a song by itself. */
        fun has(id: String) = id == ROOT || id.startsWith("$ROOT:")

        /** Encoded, because Android's Bluetooth can't deal with line breaks in them. */
        private fun idOf(vararg parts: String) = ROOT + parts.joinToString("") { ":" + URLEncoder.encode(it, "UTF-8") }

        private fun partsOf(id: String): List<String>? = try {
            id.takeIf { it.startsWith("$ROOT:") }?.substringBefore(',')?.removePrefix("$ROOT:")?.split(':')
                ?.map { URLDecoder.decode(it, "UTF-8") }
        } catch (_: IllegalArgumentException) {
            null
        }

        /** The encoded ID itself has no commas. */
        private fun String.withNumber(number: Long) = "$this,,$number"

        private fun folderEntry(title: String, vararg parts: String): TreeEntry {
            val name = title.map { if (it in ",/" || it.isISOControl()) ' ' else it }.joinToString("").take(LONGEST_NAME)
            return TreeEntry("${idOf(*parts)},,,,$name", title, isFolder = true)
        }

        /** Starts with a word that says which kind it is, as an artist can be called "Unknown". */
        private fun keyOf(artist: AlbumArtist) = when (artist) {
            is AlbumArtist.Named -> "named ${artist.name.lowercase()}"
            AlbumArtist.Various -> "various"
            AlbumArtist.Unknown -> "unknown"
        }

        private const val LONGEST_NAME = 60
        private const val SHORT = 14

        private fun short(title: String) = if (title.length <= SHORT) title else title.take(SHORT).trimEnd() + "…"
    }
}

/** A folder with music somewhere in it. [path] is like "Music/Green Day", without the storage's name. */
class MusicFolder private constructor(val path: String, val songs: List<Song>, val folders: List<MusicFolder>) {
    val name get() = path.substringAfterLast('/')
    val allSongs: List<Song> get() = songs + folders.flatMap { it.allSongs }

    fun at(path: String): MusicFolder? = when {
        path == this.path -> this
        this.path.isNotEmpty() && !path.startsWith(this.path + "/") -> null
        else -> folders.firstNotNullOfOrNull { it.at(path) }
    }

    companion object {
        /** Starts at the first folder that has more than one thing in it, which is usually "Music". */
        fun of(folders: List<SongFolder>): MusicFolder {
            var top = build("", folders)
            while (top.songs.isEmpty() && top.folders.size == 1) top = top.folders.single()
            return top
        }

        private fun build(path: String, inside: List<SongFolder>): MusicFolder {
            val (here, below) = inside.partition { it.path == path }
            val prefix = if (path.isEmpty()) "" else "$path/"
            val folders = below.groupBy { prefix + it.path.removePrefix(prefix).substringBefore('/') }
                .map { (path, inside) -> build(path, inside) }
                .sortedBy { it.name.lowercase() }
            return MusicFolder(path, here.flatMap { it.songs }, folders)
        }
    }
}
