package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.source.SourceEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceComparisonTest {
    private val song = ByteArray(10)
    private val source = FakeSource(
        mapOf(
            "Share/Artist/One/CD1/1.flac" to song,
            "Share/Artist/One/CD2/Who?.flac" to song,
            "Share/Artist/One/cover.jpg" to song,
            "Share/Artist/Two/1.flac" to song,
        ),
    )
    private val artist = FakeFolder()
    private val one = artist.folder("One")

    private suspend fun compare(id: String, copy: TargetFolder?) =
        DeviceComparison { source.list(it) }.compare(id, copy)

    private fun downloadOne() {
        one.folder("CD1").files["1.flac"] = song
        one.folder("CD2").files["Who_.flac"] = song
        one.files["cover.jpg"] = song
    }

    @Test
    fun `a complete folder is all there, whatever else is with it`() = runTest {
        downloadOne()
        one.files["mine.txt"] = song
        assertEquals(OnDevice.ALL, compare("Share/Artist/One", one))
        assertEquals(OnDevice.SOME, compare("Share/Artist", artist))
        artist.folder("Two").files["1.flac"] = song
        assertEquals(OnDevice.ALL, compare("Share/Artist", artist))
    }

    @Test
    fun `anything missing or a different size makes it partial`() = runTest {
        downloadOne()
        one.folder("CD2").files["Who_.flac"] = ByteArray(9)
        assertEquals(OnDevice.SOME, compare("Share/Artist/One", one))
        one.folder("CD2").files.clear()
        assertEquals(OnDevice.SOME, compare("Share/Artist/One", one))
        one.folders.remove("CD2")
        assertEquals(OnDevice.SOME, compare("Share/Artist/One", one))
    }

    @Test
    fun `an album is complete without its playlists, but a folder of playlists isn't`() = runTest {
        val server = FakeSource(
            listOf("Album/1.mp3", "Album/album.m3u", "Discs/CD1/1.mp3", "Discs/all.M3U8", "Lists/a.m3u", "Lists/b.m3u")
                .associate { "Share/$it" to song },
        )
        val device = FakeFolder()
        device.folder("Album").files["1.mp3"] = song
        device.folder("Discs").folder("CD1").files["1.mp3"] = song
        device.folder("Lists").files["a.m3u"] = song
        suspend fun compare(name: String) =
            DeviceComparison { server.list(it) }.compare("Share/$name", device.existingFolder(name))
        assertEquals(OnDevice.ALL, compare("Album"))
        assertEquals(OnDevice.ALL, compare("Discs"))
        assertEquals(OnDevice.SOME, compare("Lists"))

        device.folder("Album").files["album.m3u"] = song
        device.folder("Album").files.remove("1.mp3")
        assertEquals(OnDevice.SOME, compare("Album"))
    }

    @Test
    fun `folders without any of the files count as not there`() = runTest {
        assertEquals(OnDevice.NONE, compare("Share/Artist", null))
        assertEquals(emptyList<String>(), source.lists)
        one.folder("CD1").files["1.flac.part"] = song
        assertEquals(OnDevice.NONE, compare("Share/Artist", artist))
    }

    @Test
    fun `a downloaded folder compares as complete`() = runTest {
        val files = listOf("a?", "a*", "sub/b", "sub/b?").associate { "Share/Album/$it" to song + it.toByteArray() }
        val server = FakeSource(files)
        val target = FakeFolder()
        val album = SourceEntry("Share/Album", "Album", isFolder = true)
        Downloader(server, target) {}.download(album, listOf("Album"))
        assertEquals(
            OnDevice.ALL,
            DeviceComparison { server.list(it) }.compare("Share/Album", target.existingFolder("Album")),
        )
    }

    @Test
    fun `empty folders on the server don't count as missing, unreadable ones do`() = runTest {
        downloadOne()
        val listing = DeviceComparison { id ->
            val entries = source.list(id)
            if (id == "Share/Artist/One") entries + entries.first().copy(id = "Share/empty", name = "empty") else entries
        }
        assertEquals(OnDevice.ALL, listing.compare("Share/Artist/One", one))
        source.denied += "Share/empty"
        assertEquals(OnDevice.SOME, listing.compare("Share/Artist/One", one))
    }

    @Test
    fun `stops as soon as the answer is known`() = runTest {
        val many = FakeSource((1..50).associate { "Share/Big/$it/song" to song })
        val copy = FakeFolder().apply { folder("1").files["song"] = song }
        assertEquals(OnDevice.SOME, DeviceComparison { many.list(it) }.compare("Share/Big", copy))
        assertEquals(listOf("Share/Big", "Share/Big/1", "Share/Big/2"), many.lists)
    }
}
