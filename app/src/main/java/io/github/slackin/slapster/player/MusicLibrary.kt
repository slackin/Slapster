package io.github.slackin.slapster.player

/** Tags are null where the file doesn't have them. */
data class Song(
    val id: Long,
    val title: String,
    val artist: String?,
    val albumArtist: String?,
    val album: String?,
    /** Android's ID. For telling albums apart, see [Album]. */
    val albumId: Long,
    /** Disc number times 1000 plus track number, or 0. */
    val track: Int,
    val durationMs: Long,
    /** Such as "/storage/ABCD-1234/Music/Green Day/Dookie/1.mp3". */
    val path: String,
    val sizeBytes: Long = 0,
) {
    /** Path without the storage's own name, such as "Music/Green Day/Dookie". */
    val folder: String = folderOf(path)

    val trackNumber: Int? get() = (track % 1000).takeIf { it > 0 }
}

data class Video(
    val id: Long,
    val title: String,
    val durationMs: Long,
    val isLandscape: Boolean,
    val path: String,
)

/** Who an album is by. */
sealed interface AlbumArtist {
    data class Named(val name: String) : AlbumArtist
    data object Various : AlbumArtist
    data object Unknown : AlbumArtist
}

data class Album(val id: String, val name: String?, val artist: AlbumArtist, val songs: List<Song>) {
    /**
     * Whether this is only a folder with songs that don't say which album they are
     * from. Android gives those the folder's name, but nothing else about an album.
     */
    val isLoose: Boolean by lazy {
        val hasNoAlbum = songs.all {
            it.album == null || (it.albumArtist == null && it.album.equals(it.folder.substringAfterLast('/'), true))
        }
        hasNoAlbum && (songs.all { it.track == 0 } || hasRepeatedTracks(songs))
    }
}

data class Artist(val artist: AlbumArtist, val albums: List<Album>) {
    val songs get() = albums.flatMap { it.songs }
}

data class SongFolder(val path: String, val songs: List<Song>) {
    val name get() = path.substringAfterLast('/')
}

class MusicLibrary(songs: List<Song>) {
    val songs: List<Song> = songs.sortedBy { sortKey(it.title) }

    val albums: List<Album> = groupByAlbum(songs)
        .map { (id, songs) ->
            Album(id, songs.first().album, artistOf(songs), songs.sortedWith(compareBy({ it.track }, { it.title })))
        }
        .sortedBy { sortKey(it.name) }

    val artists: List<Artist> = albums
        .groupBy { (it.artist as? AlbumArtist.Named)?.name?.lowercase() ?: it.artist }
        .map { (_, albums) -> Artist(albums.first().artist, albums) }
        // Various and unknown artists go last.
        .sortedWith(compareBy({ it.artist !is AlbumArtist.Named }, { sortKey((it.artist as? AlbumArtist.Named)?.name) }))

    val folders: List<SongFolder> = songs.groupBy { it.folder }
        .map { (path, songs) -> SongFolder(path, songs.sortedWith(compareBy({ it.track }, { it.title }))) }
        .sortedBy { it.path.lowercase() }

    private val songsById = songs.associateBy { it.id }

    private val songsByPath = songs.associateBy { it.path.lowercase() }
    private val songsByFileName = songs.groupBy { it.path.substringAfterLast('/').lowercase() }

    private val albumsBySong by lazy { albums.flatMap { album -> album.songs.map { it.id to album } }.toMap() }

    fun song(id: Long): Song? = songsById[id]

    fun albumOf(song: Song): Album? = albumsBySong[song.id]

    fun songAt(path: String): Song? = songsByPath[path.lowercase()]

    fun songsNamed(fileName: String): List<Song> = songsByFileName[fileName.lowercase()].orEmpty()

    /** Songs with every word of [text] somewhere in their title, artist or album. */
    fun search(text: String): List<Song> {
        val words = text.lowercase().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return songs.filter { song ->
            val tags = listOfNotNull(song.title, song.artist, song.albumArtist, song.album).joinToString("\n").lowercase()
            words.all { it in tags }
        }
    }
}

private val discFolder = Regex("(cd|dis[ck]) ?\\d+", RegexOption.IGNORE_CASE)

/**
 * Finds out which songs are on the same album, and gives each album an ID.
 *
 * Tags can't be taken literally. Compilations often have another "album artist"
 * for every singer, or none, and Android's own album ID splits them up. So songs
 * with the same album name belong together if they are in the same folder, or if
 * their folders have the same album artist throughout.
 */
private fun groupByAlbum(songs: List<Song>): Map<String, List<Song>> = songs
    .groupBy { it.album?.lowercase() to albumFolderOf(it).lowercase() }
    .flatMap { (key, songs) ->
        val (album, folder) = key
        val artists = songs.groupBy { it.albumArtist?.lowercase() }
        when {
            // Two albums that happen to share a name, such as "Greatest Hits".
            artists.size > 1 && hasRepeatedTracks(songs) -> artists.map { (artist, songs) -> (album to artist) to songs }
            // Lets the discs of an album be in different places.
            artists.size == 1 && album != null && artists.keys.single() != null ->
                listOf((album to artists.keys.single()) to songs)
            else -> listOf((album to "/$folder") to songs)
        }
    }
    .groupBy({ (id, _) -> "${id.first.orEmpty()}\n${id.second.orEmpty()}" }, { (_, songs) -> songs })
    .mapValues { (_, parts) -> parts.flatten() }

/** Folders like "CD1" are only part of an album. */
private fun albumFolderOf(song: Song): String =
    if (discFolder.matches(song.folder.substringAfterLast('/'))) song.folder.substringBeforeLast('/', "") else song.folder

/** Discs can have the same numbers in different "CD1" folders, but one folder can't. */
private fun hasRepeatedTracks(songs: List<Song>): Boolean {
    val tracks = songs.filter { it.track > 0 }.map { it.folder to it.track }
    return tracks.size != tracks.distinct().size
}

/** Whoever has most of the album, going by the album artist tags if there are any. */
private fun artistOf(songs: List<Song>): AlbumArtist {
    val albumArtists = songs.mapNotNull { it.albumArtist }
    val names = albumArtists.ifEmpty { songs.mapNotNull { it.artist } }
    val (name, count) = names.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return AlbumArtist.Unknown
    return when {
        name.lowercase() in variousNames || count * 2 < songs.size -> AlbumArtist.Various
        else -> AlbumArtist.Named(name)
    }
}

private val variousNames = setOf("various", "various artists", "va")

/** Ignores case and a leading "The". Names that are missing go last. */
private fun sortKey(name: String?): String = name?.lowercase()?.removePrefix("the ") ?: "￿"
