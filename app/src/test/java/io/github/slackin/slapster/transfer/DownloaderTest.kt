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
}
