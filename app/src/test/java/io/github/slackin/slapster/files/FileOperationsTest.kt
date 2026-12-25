package io.github.slackin.slapster.files

import io.github.slackin.slapster.transfer.FakeFolder
import io.github.slackin.slapster.transfer.StorageException
import io.github.slackin.slapster.transfer.folderId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FileOperationsTest {
    private val card = FakeFolder("card:", "card")
    private val internal = FakeFolder("primary:", "primary")

    /** Every file below a folder, as "path=text". */
    private fun FakeFolder.all(path: String = ""): Set<String> =
        files.map { (name, content) -> "$path$name=${content.decodeToString()}" }.toSet() +
            folders.flatMap { (name, folder) -> folder.all("$path$name/") }

    private fun FakeFolder.put(vararg files: String): FakeFolder {
        for (file in files) {
            val path = file.substringBefore('=').split('/')
            path.dropLast(1).fold(this) { folder, name -> folder.folder(name) }
                .files[path.last()] = file.substringAfter('=').encodeToByteArray()
        }
        return this
    }

    private suspend fun move(from: FakeFolder, to: FakeFolder, vararg names: String, on: OnConflict = OnConflict.SKIP) =
        FileOperations().transfer(from, names.toList(), to, isMove = true, on)

    private suspend fun copy(from: FakeFolder, to: FakeFolder, vararg names: String, on: OnConflict = OnConflict.SKIP) =
        FileOperations().transfer(from, names.toList(), to, isMove = false, on)

    private suspend fun assertFails(action: suspend () -> Unit) {
        try {
            action()
        } catch (_: StorageException) {
            return
        }
        fail("Should have failed")
    }

    @Test
    fun `moving within one storage copies nothing`() = runTest {
        card.put("Album/CD1/1.mp3=a", "Album/cover.jpg=b", "x.mp3=x").folder("Artist")
        assertEquals(FileSummary(done = 2), move(card, card.folder("Artist"), "Album", "x.mp3"))
        assertEquals(setOf("Artist/Album/CD1/1.mp3=a", "Artist/Album/cover.jpg=b", "Artist/x.mp3=x"), card.all())
        assertEquals(2, card.folder("Artist").moves)
    }

    @Test
    fun `moving to another storage copies everything, then deletes it`() = runTest {
        internal.put("Album/CD1/1.mp3=a", "Album/cover.jpg=b", "stays.mp3=x")
        internal.folder("Album").folder("Empty")
        assertEquals(FileSummary(done = 1), move(internal, card, "Album"))
        assertEquals(setOf("Album/CD1/1.mp3=a", "Album/cover.jpg=b"), card.all())
        assertTrue("Empty" in card.folder("Album").folders)
        assertEquals(setOf("stays.mp3=x"), internal.all())
        assertEquals(emptySet<String>(), internal.folders.keys)
    }

    @Test
    fun `copying keeps the original, and reports progress`() = runTest {
        internal.put("Album/1.mp3=abc", "Album/2.mp3=de")
        val reports = mutableListOf<FileProgress>()
        FileOperations(reports::add).transfer(internal, listOf("Album"), card, isMove = false, OnConflict.SKIP)
        assertEquals(internal.all(), card.all())
        assertEquals(setOf("Album/1.mp3=abc", "Album/2.mp3=de"), card.all())
        assertEquals(FileProgress(2, 2, 5, 5), reports.last())
    }

    @Test
    fun `nothing is ever replaced`() = runTest {
        internal.put("a.mp3=new", "b.mp3=new", "Album/1.mp3=new")
        card.put("A.MP3=mine", "Album/1.mp3=mine")
        assertEquals(FileSummary(done = 1, skipped = 2), move(internal, card, "a.mp3", "b.mp3", "Album"))
        assertEquals(setOf("A.MP3=mine", "b.mp3=new", "Album/1.mp3=mine"), card.all())
        assertEquals(setOf("a.mp3=new", "Album/1.mp3=new"), internal.all())

        move(internal, card, "a.mp3", "Album", on = OnConflict.KEEP_BOTH)
        assertEquals(
            setOf("A.MP3=mine", "a (2).mp3=new", "b.mp3=new", "Album/1.mp3=mine", "Album (2)/1.mp3=new"),
            card.all(),
        )
        assertEquals(emptySet<String>(), internal.all())
    }

    @Test
    fun `folders can be combined, keeping both files when they have the same name`() = runTest {
        for (source in listOf(internal, card.folder("From"))) {
            val target = card.folder("To ${source.id}")
            source.put("Album/1.mp3=new", "Album/2.mp3=new", "Album/CD2/3.mp3=new", "song=new")
            target.put("Album/1.mp3=mine", "Album/CD2/4.mp3=mine", "song/x=mine")
            assertEquals(FileSummary(done = 2), move(source, target, "Album", "song", on = OnConflict.COMBINE))
            assertEquals(
                setOf(
                    "Album/1.mp3=mine", "Album/1 (2).mp3=new", "Album/2.mp3=new",
                    "Album/CD2/3.mp3=new", "Album/CD2/4.mp3=mine", "song/x=mine", "song (2)=new",
                ),
                target.all(),
            )
            assertEquals(emptySet<String>(), source.all())
            assertFalse("Album" in source.folders)
        }
    }

    @Test
    fun `combining doesn't make a second copy of the same file`() = runTest {
        internal.put("Album/1.mp3=same", "Album/2.mp3=abcd")
        card.put("Album/1.mp3=same", "Album/2.mp3=abce")
        val combined = setOf("Album/1.mp3=same", "Album/2.mp3=abce", "Album/2 (2).mp3=abcd")
        val original = internal.all()
        copy(internal, card, "Album", on = OnConflict.COMBINE)
        assertEquals(combined, card.all())
        assertEquals(original, internal.all())

        internal.folder("Album").delete("2.mp3")
        val reports = mutableListOf<FileProgress>()
        FileOperations(reports::add).transfer(internal, listOf("Album"), card, isMove = true, OnConflict.COMBINE)
        assertEquals(combined, card.all())
        assertEquals(emptySet<String>(), internal.folders.keys)
        assertEquals(FileProgress(1, 1, 4, 4), reports.last())
    }

    @Test
    fun `a folder isn't moved or copied into itself`() = runTest {
        card.put("Album/CD1/1.mp3=a", "Album 2/x=x")
        val inside = card.folder("Album").folder("CD1")
        assertEquals(FileSummary(skipped = 1), move(card, inside, "Album"))
        assertEquals(FileSummary(skipped = 1), copy(card, card.folder("Album"), "Album"))
        assertEquals(FileSummary(done = 1), move(card, card.folder("Album"), "Album 2"))
        assertEquals(setOf("Album/CD1/1.mp3=a", "Album/Album 2/x=x"), card.all())
    }

    @Test
    fun `a folder isn't combined with the one it is in`() = runTest {
        card.put("B/B/B/song.mp3=a", "B/other.mp3=b")
        move(card.folder("B"), card, "B", on = OnConflict.COMBINE)
        assertEquals(setOf("B/other.mp3=b", "B (2)/B/song.mp3=a"), card.all())
    }

    @Test
    fun `combining a folder with itself under another ID loses nothing`() = runTest {
        card.put("Album/1.mp3=a", "Album/2.mp3=b")
        move(card.alias("other app:"), card, "Album", on = OnConflict.COMBINE)
        assertEquals(setOf("a", "b"), card.all().map { it.substringAfter('=') }.toSet())
        assertEquals(2, card.all().size)
    }

    @Test
    fun `new names don't collide with each other`() = runTest {
        internal.put("x.mp3=1", "x (2).mp3=2")
        card.put("x.mp3=mine")
        move(internal, card, "x.mp3", "x (2).mp3", on = OnConflict.KEEP_BOTH)
        assertEquals(setOf("x.mp3=mine", "x (2).mp3=1", "x (2) (2).mp3=2"), card.all())
    }

    @Test
    fun `the same folder always has the same ID`() {
        val storage = "com.android.externalstorage.documents"
        assertEquals("primary:documents", folderId(storage, "home:"))
        assertEquals(folderId(storage, "primary:Documents/Songs"), folderId(storage, "home:songs"))
        assertEquals(folderId(storage, "ABCD-1234:Music/BOX"), folderId(storage, "ABCD-1234:Music/Box"))
        assertFalse(folderId("other.app", "home:") == folderId(storage, "home:"))
    }

    @Test
    fun `copying in the same folder makes a second one, and moving does nothing`() = runTest {
        card.put("a.b.mp3=a", "Vol. 1/x=x")
        for (choice in OnConflict.entries) copy(card, card, "a.b.mp3", on = choice)
        copy(card, card, "Vol. 1", on = OnConflict.COMBINE)
        assertEquals(FileSummary(skipped = 1), move(card, card, "a.b.mp3", on = OnConflict.KEEP_BOTH))
        assertEquals(
            setOf("a.b.mp3=a", "a.b (2).mp3=a", "a.b (3).mp3=a", "a.b (4).mp3=a", "Vol. 1/x=x", "Vol. 1 (2)/x=x"),
            card.all(),
        )
    }

    @Test
    fun `originals stay when the copy fails`() = runTest {
        val before = internal.put("Album/1.mp3=abcdef", "Album/2.mp3=abcdef").all()
        card.folder("Album").isFull = true
        assertFails { move(internal, card, "Album", on = OnConflict.COMBINE) }
        assertEquals(before, internal.all())

        card.folder("Album").apply { isFull = false; isCutShort = true }
        assertFails { move(internal, card, "Album", on = OnConflict.COMBINE) }
        assertEquals(before, internal.all())
        assertEquals("A broken copy shouldn't stay", emptySet<String>(), card.all())
    }

    @Test
    fun `what arrives in a folder while it is moved isn't deleted`() = runTest {
        internal.put("Album/1.mp3=a")
        val album = internal.folder("Album")
        album.onRead = { album.put("download.mp3=new") }
        move(internal, card, "Album")
        assertEquals(setOf("Album/download.mp3=new"), internal.all())
        assertEquals(setOf("Album/1.mp3=a"), card.all())
    }

    @Test
    fun `cancelling a move leaves every file in one of the two places`() = runTest {
        internal.put("Album/1.mp3=a", "Album/2.mp3=b", "Album/3.mp3=c")
        internal.folder("Album").onRead = { if (it == "2.mp3") throw CancellationException() }
        try {
            move(internal, card, "Album")
            fail("Should have been cancelled")
        } catch (_: CancellationException) {
        }
        assertEquals(setOf("Album/1.mp3=a"), card.all())
        assertEquals(setOf("Album/2.mp3=b", "Album/3.mp3=c"), internal.all())
    }

    @Test
    fun `deleting removes only what was chosen`() = runTest {
        card.put("Album/CD1/1.mp3=abc", "Album/cover.jpg=d", "a.mp3=e", "b.mp3=f")
        assertEquals(FileCount(3, 5), card.count(listOf("Album", "a.mp3")))
        assertEquals(FileSummary(done = 2), FileOperations().delete(card, listOf("Album", "a.mp3")))
        assertEquals(setOf("b.mp3=f"), card.all())
    }

    @Test
    fun `names that the card can't store are changed`() = runTest {
        internal.put("What?/Who?.mp3=a")
        move(internal, card, "What?")
        assertEquals(setOf("What_/Who_.mp3=a"), card.all())
        assertEquals(emptySet<String>(), internal.all())
    }
}
