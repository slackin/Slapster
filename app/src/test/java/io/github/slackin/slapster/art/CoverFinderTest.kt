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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverFinderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val covers by lazy { CoverStore(folder.root.resolve("covers")) }
    private val internet = FakeInternet()
    private var nextId = 1L

    /** As in Android's index, [album] is the folder's name if the file doesn't say. */
    private fun song(title: String, artist: String?, folder: String, album: String = folder.substringAfterLast('/'), track: Int = 0) =
        Song(nextId++, title, artist, null, album, 1, track, 1000, "/storage/0A1B-2C3D/$folder/$title.mp3")

    private suspend fun find(music: MusicLibrary, vararg withPicture: Song): CoverSearch {
        var last = CoverSearch()
        val ids = withPicture.map { it.id }
        findCovers(music, covers, internet.covers, isInFiles = { art -> art.files.any { it in ids } }) { last = it }
        return last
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
        assertFalse(internet.searches.any { "Nevermind" in it })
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
