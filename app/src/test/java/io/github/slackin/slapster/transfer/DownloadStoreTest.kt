package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.R
import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun request(name: String, files: List<FileToDownload>? = null) = DownloadRequest(
        Server(Protocol.DLNA, "10.0.0.2", null, "http://10.0.0.2:8200/x.xml"),
        SourceEntry("Share/$name", name, isFolder = true),
        listOf("Ärtist", name),
        skipsCopies = name == "Running",
        files,
    )

    @Test
    fun `unfinished downloads come back, and running ones start over`() {
        val store = DownloadStore(folder.root.resolve("downloads.json"))
        val files = listOf(FileToDownload(SourceEntry("a", "a.mp3", false, 7), listOf("X")))
        val running = DownloadStatus.Running(DownloadProgress(1, 2, 3, 4))
        store.save(
            listOf(
                DownloadItem(1, request("Done"), DownloadStatus.Done(DownloadSummary(downloaded = 1))),
                DownloadItem(2, request("Running"), running),
                DownloadItem(3, request("Waiting", files)),
                DownloadItem(4, request("Cancelled"), DownloadStatus.Cancelled),
                DownloadItem(5, request("Failed"), DownloadStatus.Failed(R.string.error_unreachable)),
            ),
        )
        assertEquals(
            listOf(
                DownloadItem(2, request("Running"), DownloadStatus.Queued),
                DownloadItem(3, request("Waiting", files), DownloadStatus.Queued),
                DownloadItem(5, request("Failed"), DownloadStatus.Failed(R.string.error_interrupted)),
            ),
            store.load(),
        )
    }

    @Test
    fun `nothing unfinished leaves no file, and a broken file is ignored`() {
        val file = folder.root.resolve("downloads.json")
        val store = DownloadStore(file)
        file.writeText("[{\"id\":")
        assertEquals(emptyList<DownloadItem>(), store.load())
        store.save(emptyList())
        assertFalse(file.exists())
        assertEquals(emptyList<DownloadItem>(), store.load())
    }
}
