package io.github.slackin.slapster.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicLibraryTest {
    private var nextId = 1L

    private fun song(
        title: String,
        artist: String? = null,
        album: String? = null,
        albumId: Long = 1,
        albumArtist: String? = null,
        track: Int = 0,
        folder: String = "Music",
    ) = Song(nextId++, title, artist, albumArtist, album, albumId, track, 1000, "/storage/0A1B-2C3D/$folder/$title.mp3")

    private fun named(name: String) = AlbumArtist.Named(name)

    @Test
    fun `albums play in disc and track order`() {
        val library = MusicLibrary(
            listOf(
                song("d2t1", track = 2001),
                song("d1t10", track = 1010),
                song("d1t2", track = 1002),
            ),
        )
        assertEquals(listOf("d1t2", "d1t10", "d2t1"), library.albums.single().songs.map { it.title })
        assertEquals(listOf(2, 10, 1), library.albums.single().songs.map { it.trackNumber })
        assertNull(song("no track").trackNumber)
    }

    @Test
    fun `an album is by its album artist, or by most of its singers`() {
        val library = MusicLibrary(
            listOf(
                song("a", "Norah Jones", "Feels Like Home", 1),
                song("b", "Norah Jones", "Feels Like Home", 1),
                song("c", "Norah Jones feat. Dolly Parton", "Feels Like Home", 1),
                song("d", "Auli'i Cravalho", "Moana", 2, albumArtist = "Various Artists"),
                song("e", "A", "Punk Goes 80s", 3),
                song("f", "B", "Punk Goes 80s", 3),
                song("g", "C", "Punk Goes 80s", 3),
                song("h", album = "Mystery", albumId = 4),
            ),
        )
        assertEquals(
            mapOf(
                "Feels Like Home" to named("Norah Jones"),
                "Moana" to AlbumArtist.Various,
                "Punk Goes 80s" to AlbumArtist.Various,
                "Mystery" to AlbumArtist.Unknown,
            ),
            library.albums.associate { it.name to it.artist },
        )
        assertEquals(
            listOf(named("Norah Jones") to 1, AlbumArtist.Unknown to 1, AlbumArtist.Various to 2).toSet(),
            library.artists.map { it.artist to it.albums.size }.toSet(),
        )
        assertEquals("the named artist comes first", named("Norah Jones"), library.artists.first().artist)
    }

    @Test
    fun `an album isn't split by singer, or by disc folder, or mixed with another`() {
        fun cast(singer: String, disc: Int) =
            song(singer, singer, "Hamilton", albumId = nextId, folder = "Music/Hamilton/CD$disc")
        val library = MusicLibrary(
            listOf(cast("A", 1), cast("B", 1), cast("C", 2), song("x", "Queen", "Greatest Hits", folder = "Music/Queen")) +
                song("y", "ABBA", "Greatest Hits", folder = "Music/ABBA") +
                song("z", "Cher", "Live", albumArtist = "Cher", folder = "a") +
                song("z2", "Cher", "Live", albumArtist = "Cher", folder = "b"),
        )
        assertEquals(
            listOf("Greatest Hits" to 1, "Greatest Hits" to 1, "Hamilton" to 3, "Live" to 2),
            library.albums.map { it.name to it.songs.size },
        )
        assertEquals(AlbumArtist.Various, library.albums[2].artist)
    }

    @Test
    fun `singers tagged as album artists don't split an album, but repeated tracks do`() {
        fun hit(artist: String, track: Int, album: String) =
            song("$artist $track", artist, album, albumArtist = artist, track = track, folder = "Music/All")
        val library = MusicLibrary(
            listOf(hit("Lin", 1, "Hamilton"), hit("Lin", 2, "Hamilton"), hit("Phillipa", 3, "Hamilton")) +
                listOf(hit("Leslie", 4, "Hamilton"), hit("Daveed", 5, "Hamilton")) +
                listOf(hit("Queen", 1, "Greatest Hits"), hit("Queen", 2, "Greatest Hits")) +
                listOf(hit("ABBA", 1, "Greatest Hits"), hit("ABBA", 2, "Greatest Hits")),
        )
        assertEquals(
            setOf(
                Triple("Hamilton", AlbumArtist.Various, 5),
                Triple("Greatest Hits", named("Queen"), 2),
                Triple("Greatest Hits", named("ABBA"), 2),
            ),
            library.albums.map { Triple(it.name, it.artist, it.songs.size) }.toSet(),
        )
        assertEquals("IDs are unique", 3, library.albums.map { it.id }.toSet().size)
    }

    @Test
    fun `sorting ignores case and The, and artists are merged across spellings`() {
        val library = MusicLibrary(
            listOf(
                song("1", "The Offspring", "x", 1),
                song("2", "outKast", "y", 2),
                song("3", "OutKast", "z", 3),
                song("4", "Nirvana", "w", 4),
            ),
        )
        assertEquals(
            listOf("nirvana", "the offspring", "outkast"),
            library.artists.map { (it.artist as AlbumArtist.Named).name.lowercase() },
        )
    }

    @Test
    fun `search finds every word in any tag`() {
        val library = MusicLibrary(
            listOf(song("Basket Case", "Green Day", "Dookie"), song("She", "Green Day", "Dookie"), song("Greens", "X")),
        )
        assertEquals(listOf("Basket Case"), library.search(" green  case ").map { it.title })
        assertEquals(3, library.search("GREEN").size)
        assertEquals(emptyList<Song>(), library.search("  "))
    }

    @Test
    fun `folders drop the storage name`() {
        assertEquals("Music/Green Day", folderOf("/storage/0A1B-2C3D/Music/Green Day/1.mp3"))
        assertEquals("Music", folderOf("/storage/emulated/0/Music/1.mp3"))
        assertEquals("", folderOf("/storage/0A1B-2C3D/1.mp3"))
        assertEquals("", folderOf(""))
    }
}
