package io.github.slackin.slapster

import io.github.slackin.slapster.source.SourceEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadPathTest {
    private fun path(vararg names: String) =
        names.indices.map { Folder(names.take(it + 1).joinToString("/"), names[it]) }

    private fun downloadPath(folders: List<Folder>, base: List<Folder>?) = downloadPath(
        SourceEntry(folders.last().id, folders.last().name, isFolder = true),
        folders.dropLast(1),
        base,
    )

    private val library = path("Media", "Music")

    @Test
    fun `layout is kept below the default folder`() {
        val album = path("Media", "Music", "Norah Jones", "Feels Like Home")
        assertEquals(listOf("Norah Jones", "Feels Like Home"), downloadPath(album, library))
    }

    @Test
    fun `the default folder itself goes straight into the download folder`() =
        assertEquals(emptyList<String>(), downloadPath(library, library))

    @Test
    fun `layout is kept below the share outside the default folder`() {
        assertEquals(listOf("Books", "Dune"), downloadPath(path("Media", "Books", "Dune"), library))
        assertEquals(listOf("Music"), downloadPath(library, null))
        assertEquals(emptyList<String>(), downloadPath(path("Media"), library))
    }

    @Test
    fun `files go in their folder and names are made safe`() {
        val song = SourceEntry("x", "1.mp3", isFolder = false)
        assertEquals(listOf("AC_DC"), downloadPath(song, path("Media", "Music", "AC/DC"), library))
        assertEquals(emptyList<String>(), downloadPath(song, library, library))
    }

    @Test
    fun `in a chosen folder, an album keeps its own folder and a song doesn't`() {
        assertEquals(listOf("Green Day", "Dookie_"), SourceEntry("x", "Dookie?", true).folderIn(listOf("Green Day")))
        assertEquals(listOf("Green Day"), SourceEntry("x", "1.mp3", false).folderIn(listOf("Green Day")))
    }

    @Test
    fun `a default at the server's top level keeps share names`() =
        assertEquals(listOf("Media", "Music"), downloadPath(library, emptyList()))
}
