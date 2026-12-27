package io.github.slackin.slapster.art

import io.github.slackin.slapster.player.MediaKind
import io.github.slackin.slapster.player.MusicLibrary
import io.github.slackin.slapster.player.Song
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverFinderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var covers: CoverStore
    private val internet = FakeInternet()
    private var nextId = 1L

    /** As in Android's index, [album] is the folder's name if the file doesn't say. */
    private fun song(title: String, artist: String?, folder: String, album: String = folder.substringAfterLast('/'), track: Int = 0) =
        Song(nextId++, title, artist, null, album, 1, track, 1000, "/storage/0A1B-2C3D/$folder/$title.mp3")

    private suspend fun find(music: MusicLibrary, vararg withPicture: Song): CoverSearch {
        var last = CoverSearch()
        val ids = withPicture.map { it.id }
        val isInFiles: suspend (ArtSource) -> Boolean = { art ->
            opened += art.files
            art.files.any { it in ids }
        }
        findCovers(music, covers, internet.covers, isInFiles) { last = it }
        return last
    }

    /** The songs that were opened to see if they have a picture. */
    private val opened = mutableListOf<Long>()

    /** As if the app was closed and opened again. */
    @Before
    fun restart() {
        covers = CoverStore(folder.root.resolve("covers"))
        internet.requests.clear()
        opened.clear()
    }

    /** One album each, that MusicBrainz knows. The names have to be in alphabetical order. */
    private fun albums(vararg names: String): MusicLibrary {
        internet.search = { query -> FakeInternet.albums(*names.filter { "\"$it\"" in query }.map { FakeInternet.album(it, it, "X") }.toTypedArray()) }
        return MusicLibrary(names.map { song("1", "X", "Music/$it", track = 1) })
    }

    private suspend fun findFailing(music: MusicLibrary) = runCatching { find(music) }.exceptionOrNull() as OnlineException

    @Test
    fun `nothing is checked twice, also after a restart`() = runTest {
        val music = albums("Found", "Missing", "Own")
        internet.pictures = setOf("Found")
        val own = music.albums[2].songs.single()
        assertEquals(3, find(music, own).albumsChecked)
        assertEquals(2, internet.searches.size)

        restart()
        val again = find(music, own)
        assertEquals(emptyList<String>(), internet.requests)
        assertEquals(emptyList<Long>(), opened)
        assertEquals(3, again.albumsChecked)
        assertEquals(listOf("Missing · X"), again.notFound)
        assertEquals(again, covers.progressIn(music).copy(status = SearchStatus.RUNNING))

        // A new album is the only one that is checked.
        val more = MusicLibrary(music.songs + song("1", "X", "Music/New", track = 1))
        assertEquals(3, covers.progressIn(more).albumsChecked)
        find(more, own)
        assertEquals(1, internet.searches.size)
        assertEquals(1, opened.size)
    }

    @Test
    fun `an interrupted search goes on where it stopped`() = runTest {
        val music = albums("A", "B", "C", "D", "E", "F")
        internet.pictures = setOf("A", "D")
        val search = internet.search
        internet.search = { if ("\"A\"" in it || "\"B\"" in it) search(it) else throw OnlineException() }
        findFailing(music)
        assertEquals("gives up after three in a row", 5, internet.searches.size)
        assertEquals(2, covers.progressIn(music).albumsChecked)

        restart()
        internet.search = search
        val result = find(music)
        assertEquals(4, internet.searches.size)
        assertFalse(internet.searches.any { "\"A\"" in it || "\"B\"" in it })
        assertEquals(1, result.found)
        assertEquals(6, result.albumsChecked)
        assertEquals(listOf("B · X", "C · X", "E · X", "F · X"), result.notFound)
    }

    @Test
    fun `an album that can't be looked up doesn't hold up the others`() = runTest {
        val music = albums("A", "B", "C", "D", "E")
        internet.pictures = setOf("E")
        val search = internet.search
        internet.search = { if ("\"A\"" in it || "\"B\"" in it || "\"D\"" in it) throw OnlineException(isBusy = true) else search(it) }
        assertTrue(findFailing(music).isBusy)
        assertNotNull(covers.file(music.albums[4].coverKey))
        assertEquals(2, covers.progressIn(music).albumsChecked)

        restart()
        findFailing(music)
        assertEquals("only those are tried again", 3, internet.searches.size)
    }

    @Test
    fun `everything can be checked again, except what was found`() = runTest {
        val music = albums("Found", "Missing")
        internet.pictures = setOf("Found")
        find(music)
        covers.forgetChecks()
        restart()
        assertEquals(1, covers.progressIn(music).albumsChecked)
        internet.pictures = setOf("Found", "Missing")
        val result = find(music)
        assertEquals(1, internet.searches.size)
        assertEquals(emptyList<String>(), result.notFound)
        assertEquals(1, result.found)
    }

    @Test
    fun `loose songs are remembered one by one`() = runTest {
        val songs = listOf("a", "b", "c", "d", "e").map { song(it, "Singer $it", "Music/Mixed") }
        val music = MusicLibrary(songs)
        internet.search = { if ("\"a\"" in it) "{}" else throw OnlineException() }
        findFailing(music)
        assertEquals(0, covers.progressIn(music).albumsChecked)
        assertEquals(listOf("a · Singer a"), covers.progressIn(music).notFound)
        restart()
        internet.search = { "{}" }
        val result = find(music)
        assertEquals(4, internet.searches.size)
        assertEquals(1, result.albumsChecked)
        assertEquals(songs.map { "${it.title} · ${it.artist}" }, result.notFound)
    }

    @Test
    fun `half a line in the list of checks does no harm`() = runTest {
        val music = albums("Missing", "Other")
        covers.setMissing(music.albums[0].coverKey)
        folder.root.resolve("covers/checked").appendText("\nmissing 12ab")
        restart()
        covers.setMissing(music.albums[1].coverKey)
        restart()
        assertEquals(2, covers.progressIn(music).albumsChecked)
    }

    @Test
    fun `only albums without any picture are looked up, and only once`() = runTest {
        val songs = listOf(
            song("1", "Green Day", "Music/Dookie", track = 1),
            song("2", "Green Day", "Music/Dookie", track = 2),
            song("3", "Nirvana", "Music/Nevermind", track = 1),
            song("4", "Nobody", "Music/Unheard of", track = 1),
            song("5", null, "Music/No artist", track = 1),
        )
        internet.search = { FakeInternet.albums(FakeInternet.album("n", "Nevermind", "Nirvana")) }
        internet.pictures = setOf("n")
        val music = MusicLibrary(songs)
        // The second song of the first album has one.
        val result = find(music, songs[1])
        assertEquals(4, result.albumsChecked)
        assertEquals(1, result.found)
        assertEquals(setOf("Unheard of · Nobody", "No artist"), result.notFound.toSet())
        assertEquals(2, internet.searches.size)
        assertNotNull(covers.file(music.albumOf(songs[2])!!.coverKey))

        internet.requests.clear()
        assertEquals(0, find(music, songs[1]).found)
        assertEquals(emptyList<String>(), internet.requests)
    }

    @Test
    fun `loose songs are looked up one by one`() = runTest {
        val a = song("Lithium", "Nirvana", "Music/Mixed")
        val b = song("Basket Case", "Green Day", "Music/Mixed")
        val c = song("Has one", "Somebody", "Music/Mixed")
        internet.search = {
            """{"recordings": [{"title": "Lithium", ${FakeInternet.credit("Nirvana")}, "releases": [{"release-group": {"id": "n"}}]}]}"""
        }
        internet.pictures = setOf("n")
        val result = find(MusicLibrary(listOf(a, b, c)), c)
        assertEquals(1, result.found)
        assertEquals(listOf("Basket Case · Green Day"), result.notFound)
        assertNotNull(covers.file(a.coverKey))
        assertTrue(internet.searches.all { "recording:" in it })
    }

    @Test
    fun `a folder of songs by one artist may be an album`() = runTest {
        val dookie = listOf(song("a", "Green Day", "Music/Dookie"), song("b", "Green Day", "Music/Dookie"))
        val main = song("c", "Madonna", "Music")
        internet.search = {
            FakeInternet.albums(FakeInternet.album("d", "Dookie", "Green Day"), FakeInternet.album("m", "Music", "Madonna"))
        }
        internet.pictures = setOf("d", "m")
        val music = MusicLibrary(dookie + main)
        assertEquals(1, find(music).found)
        assertNotNull(covers.file(music.albumOf(dookie[0])!!.coverKey))
        // The main folder isn't the album that is called "Music".
        assertNull(covers.file(music.albumOf(main)!!.coverKey))
    }

    @Test
    fun `a song's own picture comes first, then its album's, but not another loose song's`() {
        val a1 = song("a1", "X", "Music/Album", "Name", 1)
        val a2 = song("a2", "X", "Music/Album", "Name", 2)
        val loose = listOf(song("red", "Y", "Music/Mixed", track = 1), song("blue", "Z", "Music/Mixed", track = 1))
        val music = MusicLibrary(listOf(a1, a2) + loose)
        assertEquals(listOf(a2.id, a1.id), music.artOf(a2).files)
        assertEquals(listOf(a1.id, a2.id), music.albumOf(a2)!!.art.files)
        assertEquals(listOf(loose[1].id), music.artOf(loose[1]).files)
        assertTrue(music.albumOf(loose[0])!!.isLoose)
        assertFalse(music.albumOf(a1)!!.isLoose)
        assertEquals(MediaKind.MUSIC, music.artOf(a1).kind)
    }

    @Test
    fun `a wrong cover can be turned off, and isn't looked for again`() = runTest {
        val song = song("1", "Nirvana", "Music/Nevermind", track = 1)
        val music = MusicLibrary(listOf(song))
        val key = music.albumOf(song)!!.coverKey
        internet.search = { FakeInternet.albums(FakeInternet.album("n", "Nevermind", "Nirvana")) }
        internet.pictures = setOf("n")
        find(music)
        covers.setUsed(key, false)
        assertNull(covers.file(key))
        assertTrue(covers.has(key))
        internet.requests.clear()
        find(music)
        assertEquals(emptyList<String>(), internet.requests)
        covers.setUsed(key, true)
        assertEquals("n", covers.file(key)!!.readBytes().decodeToString(2))
    }

    @Test
    fun `what was found stays when the connection is lost`() = runTest {
        val songs = listOf(song("1", "Nirvana", "Music/Nevermind", track = 1), song("2", "Oasis", "Music/Zebra", track = 1))
        internet.search = {
            if ("Zebra" in it) throw OnlineException()
            FakeInternet.albums(FakeInternet.album("n", "Nevermind", "Nirvana"))
        }
        internet.pictures = setOf("n")
        val music = MusicLibrary(songs)
        val failure = runCatching { find(music) }.exceptionOrNull()
        assertTrue("$failure", failure is OnlineException)
        assertNotNull(covers.file(music.albumOf(songs[0])!!.coverKey))
    }
}
