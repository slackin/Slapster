package io.github.slackin.slapster.art

import java.net.URLDecoder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A stand-in for the two services. Pictures are a JPEG's start and the ID of what they're for. */
internal class FakeInternet {
    val requests = mutableListOf<String>()
    val searches get() = requests.filter { "musicbrainz" in it }

    /** Answers a search, given its text. */
    var search: (String) -> String = { "{}" }
    var pictures = setOf<String>()
    var failuresLeft = 0
    var retryAfterMs = 0L
    val covers = OnlineCovers(::get)

    private fun get(url: String): HttpAnswer {
        requests += URLDecoder.decode(url, "UTF-8")
        if (failuresLeft-- > 0) return HttpAnswer(503, ByteArray(0), retryAfterMs)
        if ("musicbrainz" in url) return HttpAnswer(200, search(requests.last().substringAfter("query=")).encodeToByteArray())
        val id = url.substringAfter("release-group/").substringBefore('/')
        return if (id in pictures) HttpAnswer(200, picture(id)) else HttpAnswer(404, ByteArray(0))
    }

    companion object {
        fun picture(id: String) = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + id.encodeToByteArray()

        fun albums(vararg albums: String) = """{"release-groups": [${albums.joinToString(",")}]}"""

        fun album(id: String, title: String, artist: String, type: String = "Album", more: String = "") =
            """{"id": "$id", "title": "$title", "primary-type": "$type", $more ${credit(artist)}}"""

        fun credit(artist: String) = """"artist-credit": [{"name": "$artist", "artist": {"name": "$artist"}}]"""
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class OnlineCoversTest {
    private val internet = FakeInternet()

    private fun answer(vararg albums: String) {
        internet.search = { FakeInternet.albums(*albums) }
    }

    private fun assertFound(id: String, picture: ByteArray?) =
        assertEquals(id, picture?.decodeToString(2))

    @Test
    fun `an album is preferred to a single with the same name`() = runTest {
        answer(
            FakeInternet.album("single", "Thriller", "Michael Jackson", "Single"),
            FakeInternet.album("live", "Thriller", "Michael Jackson", more = """"secondary-types": ["Live"],"""),
            FakeInternet.album("album", "Thriller", "Michael Jackson"),
        )
        internet.pictures = setOf("single", "album", "live")
        assertFound("album", internet.covers.ofAlbum("Thriller", "michael jackson"))
        assertEquals("releasegroup:\"Thriller\" AND artist:\"michael jackson\"", internet.searches.single().substringAfter("query="))
    }

    @Test
    fun `another release is tried when one has no picture`() = runTest {
        answer(FakeInternet.album("a", "Dookie", "Green Day"), FakeInternet.album("b", "Dookie", "Green Day", "Single"))
        internet.pictures = setOf("b")
        assertFound("b", internet.covers.ofAlbum("Dookie", "Green Day"))
        internet.pictures = emptySet()
        assertNull(internet.covers.ofAlbum("Dookie", "Green Day"))
    }

    @Test
    fun `something with a similar name or by someone else isn't taken`() = runTest {
        answer(
            FakeInternet.album("a", "The Thriller Demos", "Michael Jackson"),
            FakeInternet.album("b", "Thriller", "Someone Else"),
            FakeInternet.album("c", "Thriller / Off the Wall", "Michael Jackson"),
        )
        internet.pictures = setOf("a", "b", "c")
        assertNull(internet.covers.ofAlbum("Thriller", "Michael Jackson"))
    }

    @Test
    fun `editions, soundtracks and spelling don't matter`() {
        for ((a, b) in listOf(
            "Dookie (Deluxe Edition)" to "Dookie",
            "Rumours [2004 Remaster]" to "Rumours",
            "Random Access Memories (10th Anniversary Edition)" to "Random Access Memories",
            "Mezzanine CD 1" to "Mezzanine",
            "Fever - EP" to "Fever",
            "Umbrella (feat. JAY-Z) - Single" to "Umbrella",
            "Guardians of the Galaxy Awesome Mix, Vol. 1" to
                "Guardians of the Galaxy: Awesome Mix, Volume 1: Original Motion Picture Soundtrack",
            "Don’t Stop" to "Dont Stop",
            "Björk & Beyoncé" to "Bjork and Beyonce",
        )) {
            assertEquals(plainTitle(b), plainTitle(a))
        }
        for ((a, b) in listOf(
            "TRON: Legacy" to "TRON",
            "Weezer (Blue Album)" to "Weezer",
            "Nevermind (Live)" to "Nevermind",
            "+" to "÷",
        )) {
            assertNotEquals(plainTitle(b), plainTitle(a))
        }
        assertEquals("Don't Look Back", searchTitle("Don't Look Back (Deluxe Edition) [Remastered]"))
        assertEquals("What's Going On (Live)", searchTitle("What's Going On (Live)"))
        assertEquals("fever", searchTitle("Fever - EP"))
    }

    @Test
    fun `artists are also known by other names, and can have guests`() = runTest {
        answer("""{"id": "a", "title": "Animal", "primary-type": "Album", "artist-credit":
            [{"name": "Ke${'$'}ha", "artist": {"name": "Kesha", "aliases": [{"name": "Kesha Rose"}]}}]}""")
        internet.pictures = setOf("a")
        for (name in listOf("Ke${'$'}ha", "KESHA", "Kesha Rose", "Kesha feat. Someone")) {
            assertFound("a", internet.covers.ofAlbum("Animal", name))
        }
        assertNull(internet.covers.ofAlbum("Animal", "Kes"))
    }

    @Test
    fun `compilations are searched under various artists, and quotes are harmless`() = runTest {
        answer(FakeInternet.album("a", """Say \"Hi\"""", "Various Artists"))
        internet.pictures = setOf("a")
        assertFound("a", internet.covers.ofAlbum("Say \"Hi\"", null))
        val query = internet.searches.single().substringAfter("query=")
        assertTrue(query, query.startsWith("""releasegroup:"Say \"Hi\"" AND arid:"""))
    }

    @Test
    fun `a loose song gets the cover of the album that it's on most`() = runTest {
        fun release(id: String, types: String = "") = """{"release-group": {"id": "$id", "secondary-types": [$types]}}"""
        fun song(title: String, vararg on: String) =
            """{"title": "$title", ${FakeInternet.credit("Nirvana")}, "releases": [${on.joinToString(",")}]}"""
        internet.search = {
            """{"recordings": [
                ${song("Lithium", release("hits", "\"Compilation\""), release("hits", "\"Compilation\""), release("hits", "\"Compilation\""))},
                ${song("Lithium (remix)", release("remix"), release("remix"), release("remix"))},
                ${song("Lithium", release("single"), release("nevermind"), release("nevermind"))}]}"""
        }
        internet.pictures = setOf("hits", "remix", "single", "nevermind")
        assertFound("nevermind", internet.covers.ofSong("Lithium", "Nirvana"))
    }

    @Test
    fun `searches are at least a second apart, and a busy server is tried again`() = runTest {
        internet.covers.ofAlbum("A", "X")
        internet.covers.ofAlbum("B", "X")
        assertTrue("$currentTime", currentTime >= 1000)
        internet.requests.clear()
        internet.failuresLeft = 3
        internet.covers.ofAlbum("C", "X")
        assertEquals(4, internet.requests.size)

        internet.failuresLeft = 100
        try {
            internet.covers.ofAlbum("D", "X")
            fail("Should have given up")
        } catch (e: OnlineException) {
            assertTrue(e.isBusy)
        }
    }

    @Test
    fun `a busy server gets as long as it asks for`() = runTest {
        internet.failuresLeft = 1
        internet.retryAfterMs = 30_000
        internet.covers.ofAlbum("A", "X")
        assertTrue("$currentTime", currentTime >= 30_000)

        internet.requests.clear()
        internet.failuresLeft = 1
        internet.retryAfterMs = 3_600_000
        assertTrue(runCatching { internet.covers.ofAlbum("B", "X") }.exceptionOrNull() is OnlineException)
        assertEquals(1, internet.requests.size)
    }

    @Test
    fun `the login page of a public network is not an answer`() = runTest {
        for (page in listOf("<html>Log in</html>", "")) {
            val covers = OnlineCovers { HttpAnswer(200, page.encodeToByteArray()) }
            try {
                covers.ofAlbum("A", "X")
                fail("Should have failed")
            } catch (_: OnlineException) {
            }
        }
        val onlyPictures = OnlineCovers {
            val album = FakeInternet.albums(FakeInternet.album("a", "A", "X"))
            HttpAnswer(200, (if ("musicbrainz" in it) album else "<html>").encodeToByteArray())
        }
        try {
            onlyPictures.ofAlbum("A", "X")
            fail("Should have failed")
        } catch (_: OnlineException) {
        }
    }

    @Test
    fun `pictures are kept as they are`() = runTest {
        answer(FakeInternet.album("a", "A", "X"))
        internet.pictures = setOf("a")
        assertArrayEquals(FakeInternet.picture("a"), internet.covers.ofAlbum("A", "X"))
    }
}
