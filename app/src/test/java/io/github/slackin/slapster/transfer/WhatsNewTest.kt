package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.Folder
import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhatsNewTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val music = listOf(Folder("Share", "Share"), Folder("Share/Music", "Music"))

    private fun source(vararg paths: String) = FakeSource(paths.associate { "Share/Music/$it" to ByteArray(1) })

    @Test
    fun `everything below a folder is found, with the folders it is in`() = runTest {
        val source = source("a.mp3", "X/b.mp3", "X/Y/c.mp3", "Z/d.mp3")
        source.denied += "Share/Music/Z"
        var read = 0
        val files = filesBelow(music, { source.list(it) }) { read = it }!!
        assertEquals(listOf("a.mp3", "b.mp3", "c.mp3"), files.map { it.entry.name })
        assertEquals(listOf("Share", "Music", "X", "Y"), files.last().parents.map { it.name })
        assertEquals(4, read)
    }

    @Test
    fun `an unreadable folder itself is an error`() {
        val source = source("a.mp3")
        source.denied += "Share/Music"
        assertThrows(SourceException::class.java) { runTest { filesBelow(music, { source.list(it) }) } }
    }

    @Test
    fun `only what was added is new, for each folder and server on its own`() = runTest {
        val seen = SeenFiles(folder.root.resolve("seen"))
        val server = Server(Protocol.SMB, "10.0.0.2")
        assertNull(seen.load(server, "Share/Music"))
        seen.save(server, "Share/Music", filesBelow(music, { source("a", "X/b").list(it) })!!)

        val known = seen.load(server.copy(name = "NAS"), "Share/Music")!!
        val now = filesBelow(music, { source("a", "X/b", "X/ç", "New/d").list(it) })!!
        val new = now.filter { SeenFiles.fingerprint(it.entry.id) !in known }
        assertEquals(listOf("ç", "d"), new.map { it.entry.name })
        assertNull(seen.load(server, "Share"))
        assertNull(seen.load(server.copy(address = "10.0.0.3"), "Share/Music"))
        seen.save(server, "Share/Music", emptyList())
        assertEquals(emptySet<Long>(), seen.load(server, "Share/Music"))
    }

    @Test
    fun `chosen files are downloaded and nothing else`() = runTest {
        val source = source("a.mp3", "X/b.mp3", "X/c.mp3")
        val target = FakeFolder()
        val files = filesBelow(music, { source.list(it) })!!.filter { it.entry.name != "c.mp3" }
            .map { FileToDownload(it.entry, it.parents.drop(2).map { parent -> parent.name }) }
        assertEquals(DownloadSummary(downloaded = 2), Downloader(source, target) {}.download(files))
        assertEquals(setOf("a.mp3"), target.files.keys)
        assertEquals(setOf("b.mp3"), target.folders.getValue("X").files.keys)
    }
}
