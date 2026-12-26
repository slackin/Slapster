package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.SourceException.Reason
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloaderTest {
    private val song = Random(1).nextBytes(700_000)
    private val album = SourceEntry("Share/Album", "Album", isFolder = true)
    private val target = FakeFolder()

    private suspend fun FakeSource.download(entry: SourceEntry = album, vararg to: String = arrayOf("Album")) =
        Downloader(this, target, listOf(1.seconds, 1.seconds)) {}.download(entry, to.toList())

    @Test
    fun `a folder is copied with everything in it`() = runTest {
        val source = FakeSource(
            mapOf("Share/Album/CD1/01.flac" to song, "Share/Album/cover.jpg" to byteArrayOf(1), "Share/x" to song),
        )
        assertEquals(DownloadSummary(downloaded = 2), source.download())
        val copied = target.folders.getValue("Album")
        assertArrayEquals(song, copied.folders.getValue("CD1").files["01.flac"])
        assertEquals(setOf("cover.jpg"), copied.files.keys)
        assertEquals(emptySet<String>(), target.files.keys)
    }

    @Test
    fun `a single file and unsafe names work`() = runTest {
        val source = FakeSource(mapOf("Share/Who?.mp3" to song))
        val file = SourceEntry("Share/Who?.mp3", "Who?.mp3", isFolder = false, song.size.toLong())
        assertEquals(1, source.download(file, "Artist").downloaded)
        assertArrayEquals(song, target.folders.getValue("Artist").files["Who_.mp3"])
    }

    @Test
    fun `dropped connections resume where they stopped`() = runTest {
        val source = FakeSource(mapOf("Share/Album/1" to song))
        source.dropAt += listOf(0L, 100_000L, 300_000L, 300_001L, 699_999L)
        assertEquals(1, source.download().downloaded)
        assertArrayEquals(song, target.folders.getValue("Album").files["1"])
        assertEquals(listOf(0L, 0L, 100_000L, 300_000L, 300_001L, 699_999L), source.offsets)
    }

    @Test
    fun `existing files are never replaced`() = runTest {
        val mine = byteArrayOf(9)
        target.folder("Album").let { it.files["same"] = song.copyOf(); it.files["other"] = mine }
        val source = FakeSource(mapOf("Share/Album/same" to song, "Share/Album/other" to song))
        assertEquals(DownloadSummary(alreadyThere = 1, keptExisting = 1), source.download())
        assertArrayEquals(mine, target.folders.getValue("Album").files["other"])
        assertEquals(emptyList<Long>(), source.offsets)
    }

    @Test
    fun `names that become the same are only saved once`() = runTest {
        val files = listOf("Who?", "Who*", "WHO_", "Other").associate { "Share/Album/$it" to song }
        assertEquals(DownloadSummary(downloaded = 2, keptExisting = 2), FakeSource(files).download())
        assertEquals(setOf("Who_", "Other"), target.folders.getValue("Album").files.keys)
    }

    @Test
    fun `progress ends at the total, counting skipped files`() = runTest {
        target.folder("Album").files["02"] = song
        val source = FakeSource((1..9).associate { "Share/Album/0$it" to song })
        source.denied += "Share/Album/03"
        source.dropAt += 100_000L
        val reports = mutableListOf<DownloadProgress>()
        val downloader = Downloader(source, target, listOf(1.seconds)) { reports += it }
        assertEquals(
            DownloadSummary(downloaded = 7, alreadyThere = 1, unreadable = 1),
            downloader.download(album, listOf("Album")),
        )
        assertEquals(DownloadProgress(9, 9, 6_300_000, 6_300_000), downloader.progress)
        assertEquals(DownloadProgress(0, 9, 0, 6_300_000), reports.first())
    }

    @Test
    fun `unreadable files and folders don't stop the rest`() = runTest {
        val source = FakeSource(
            mapOf("Share/Album/a" to song, "Share/Album/b/c" to song, "Share/Album/d" to song),
        )
        source.denied += listOf("Share/Album/a", "Share/Album/b")
        assertEquals(DownloadSummary(downloaded = 1, unreadable = 2), source.download())
        assertEquals(setOf("d"), target.folders.getValue("Album").files.keys)
    }

    @Test
    fun `a server that stays away and full storage end the download`() {
        val source = FakeSource(mapOf("Share/Album/a" to song))
        source.isDown = true
        val lost = assertThrows(SourceException::class.java) { runTest { source.download() } }
        assertEquals(Reason.UNREACHABLE, lost.reason)

        source.isDown = false
        target.folder("Album").isFull = true
        assertThrows(StorageException::class.java) { runTest { source.download() } }
    }

    @Test
    fun `a file that ends early isn't kept`() = runTest {
        val source = FakeSource(mapOf("Share/f" to song))
        val outdated = SourceEntry("Share/f", "f", isFolder = false, sizeBytes = 800_000)
        assertEquals(DownloadSummary(unreadable = 1), source.download(outdated))
        assertEquals(emptySet<String>(), target.folders["Album"]?.files?.keys)
    }

    @Test
    fun `cancelling stops before the file is saved`() = runTest {
        val source = FakeSource(mapOf("Share/Album/a" to song))
        lateinit var job: Job
        job = launch {
            Downloader(source, target, onProgress = { job.cancel() }).download(album, emptyList())
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(emptySet<String>(), target.files.keys)
    }

    /** Each of these has its own size, except for songs that are the same. */
    private val discography = FakeSource(
        mapOf(
            "Share/All/First/1.mp3" to ByteArray(1),
            "Share/All/First/2.mp3" to ByteArray(2),
            "Share/All/First/cover.jpg" to ByteArray(3),
            "Share/All/First/Scans/back.jpg" to ByteArray(4),
            "Share/All/First Deluxe/1.mp3" to ByteArray(1),
            "Share/All/First Deluxe/3.mp3" to ByteArray(5),
            "Share/All/Second/1.mp3" to ByteArray(6),
            "Share/All/Second/2.mp3" to ByteArray(7),
            "Share/All/Second/cover.jpg" to ByteArray(8),
            "Share/All/artist.jpg" to ByteArray(9),
        ),
    )

    /** Downloads the discography without what's elsewhere, and returns which files there are then. */
    private suspend fun downloadMissing(others: Map<String, DeviceFolder> = emptyMap()): Pair<DownloadSummary, Set<String>> {
        val index = DeviceLibrary(target, others).index()
        val all = SourceEntry("Share/All", "All", isFolder = true)
        val summary = Downloader(discography, target) {}.download(all, listOf("All"), index)
        return summary to target.existingFolder("All")?.paths().orEmpty()
    }

    private fun FakeFolder.paths(): Set<String> =
        files.keys + folders.flatMap { (name, folder) -> folder.paths().map { "$name/$it" } }

    private fun FakeFolder.put(path: String, size: Int) {
        val names = path.split('/')
        names.dropLast(1).fold(this) { folder, name -> folder.folder(name) }.files[names.last()] = ByteArray(size)
    }

    private val deluxe = setOf("First Deluxe/1.mp3", "First Deluxe/3.mp3")
    private val second = setOf("Second/1.mp3", "Second/2.mp3", "Second/cover.jpg")

    @Test
    fun `an album that was moved isn't downloaded again, nor what comes with it`() = runTest {
        target.put("Artist/1999/1.mp3", 6)
        target.put("Artist/1999/2.mp3", 7)
        val (summary, files) = downloadMissing()
        assertEquals(DownloadSummary(downloaded = 7, alreadyThere = 2), summary)
        assertEquals(
            setOf("First/1.mp3", "First/2.mp3", "First/cover.jpg", "First/Scans/back.jpg", "artist.jpg") + deluxe,
            files,
        )
    }

    @Test
    fun `it can also be in another folder the user picked`() = runTest {
        val phone = FakeFolder("phone:", "phone")
        phone.put("All/Second/1.mp3", 6)
        phone.put("All/Second/2.mp3", 7)
        val (summary, files) = downloadMissing(mapOf("phone" to phone))
        assertEquals(2, summary.alreadyThere)
        assertTrue(files.none { it.startsWith("Second") })
    }

    @Test
    fun `a song that another album has too isn't missing from either`() = runTest {
        target.put("All/First/1.mp3", 1)
        target.put("All/First/2.mp3", 2)
        val (summary, files) = downloadMissing()
        assertTrue(files.containsAll(deluxe + second))
        // What's already in its place is counted, and its cover still comes.
        assertEquals(2, summary.alreadyThere)
        assertTrue("First/cover.jpg" in files)
    }

    @Test
    fun `a moved album doesn't leave a hole in another one with the same song`() = runTest {
        target.put("Artist/1998/1.mp3", 1)
        target.put("Artist/1998/2.mp3", 2)
        val (summary, files) = downloadMissing()
        assertEquals(2, summary.alreadyThere)
        assertEquals(setOf("artist.jpg") + deluxe + second, files)
    }

    @Test
    fun `only the missing songs of an album that was partly moved are downloaded`() = runTest {
        target.put("Mix/2.mp3", 7)
        val (_, files) = downloadMissing()
        assertTrue("Second/1.mp3" in files && "Second/cover.jpg" in files)
        assertTrue("Second/2.mp3" !in files)
    }

    @Test
    fun `nothing is created when everything is elsewhere`() = runTest {
        for ((name, size) in listOf("1.mp3" to 1, "2.mp3" to 2)) target.put("A/$name", size)
        for ((name, size) in listOf("1.mp3" to 6, "2.mp3" to 7)) target.put("B/$name", size)
        for ((name, size) in listOf("1.mp3" to 1, "3.mp3" to 5)) target.put("C/$name", size)
        val (summary, files) = downloadMissing()
        assertEquals(DownloadSummary(alreadyThere = 6), summary)
        assertEquals(emptySet<String>(), files)
    }
}
