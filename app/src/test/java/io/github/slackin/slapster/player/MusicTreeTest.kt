package io.github.slackin.slapster.player

import io.github.slackin.slapster.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicTreeTest {
    private var nextId = 1L

    private fun song(path: String, artist: String?, album: String?, track: Int = 0) = Song(
        nextId++, path.substringAfterLast('/').substringBeforeLast('.'), artist, artist, album, 1, track, 1000, "/storage/ABCD-1234/$path",
    )

    private val music = MusicLibrary(
        listOf(
            song("Music/Green Day/Dookie/Burnout.mp3", "Green Day", "Dookie", 1),
            song("Music/Green Day/Dookie/Chump.mp3", "Green Day", "Dookie", 2),
            song("Music/Green Day/Nimrod/Redundant.mp3", "Green Day", "Nimrod", 1),
            song("Music/AC⚡DC & co/50% off?/T.N.T..mp3", "AC⚡DC", "50% off/\n?", 1),
            song("Music/loose.mp3", null, null),
        ),
    )
    private val texts = mapOf(
        R.string.playlists to "Playlists", R.string.artists to "Artists", R.string.albums to "Albums", R.string.songs to "Songs",
        R.string.folders to "Folders", R.string.all_songs to "All songs", R.string.shuffle to "Shuffle",
        R.string.unknown_album to "Unknown album", R.string.unknown_artist to "Unknown artist", R.string.app_name to "Slapster",
    )

    private fun titled(title: String) = music.songs.first { it.title == title }

    private val mix = Playlist("own/Mix.m3u8", "Mix", true, listOf("Chump", "loose", "Chump").map { PlaylistEntry(it, titled(it)) })
    private val tree = MusicTree(music, { listOf(mix) }, texts::getValue)

    /** Opens folders by their titles, as someone in a car would. */
    private fun MusicTree.open(vararg titles: String): List<TreeEntry> =
        titles.fold(children(MusicTree.ROOT)!!) { entries, title ->
            val folder = entries.single { it.title == title }
            assertTrue(folder.isFolder)
            children(folder.id)!!
        }

    private fun MusicTree.titles(vararg titles: String) = open(*titles).map { it.title }

    private fun MusicTree.choose(title: String, vararg from: String): Selection = select(open(*from).first { it.title == title }.id)!!

    private fun Selection.titles() = songs.map { it.title }

    @Test
    fun `the first level is known without any music`() {
        assertEquals(listOf("Playlists", "Artists", "Albums", "Songs", "Folders"), tree.titles())
        val nothing = MusicTree(MusicLibrary(emptyList()), { emptyList() }, texts::getValue)
        assertEquals(tree.titles(), nothing.titles())
        for (folder in nothing.open()) assertEquals(folder.title, emptyList<TreeEntry>(), nothing.children(folder.id))
    }

    @Test
    fun `an artist's albums, and all songs together`() {
        assertEquals(listOf("AC⚡DC", "Green Day", "Unknown artist"), tree.titles("Artists"))
        assertEquals(listOf("Shuffle", "All songs", "Dookie", "Nimrod"), tree.titles("Artists", "Green Day"))
        assertEquals(listOf("Burnout", "Chump", "Shuffle"), tree.titles("Artists", "Green Day", "Dookie"))
        assertEquals("a single album is skipped", listOf("T.N.T."), tree.titles("Artists", "AC⚡DC"))

        val chump = tree.choose("Chump", "Artists", "Green Day", "All songs")
        assertEquals(listOf("Burnout", "Chump", "Redundant"), chump.titles())
        assertEquals(1, chump.startAt)
        assertFalse(chump.isShuffled)
    }

    /** Some phones take the number from the ID like this, see Qualcomm's BrowsedMediaPlayer_ext.parseQueueId. */
    private val TreeEntry.number get() = id.split(",")[2].toInt().toLong()

    @Test
    fun `songs have the number that they get in the queue`() {
        val numbers = mutableMapOf<Long, String>()
        fun check(entries: List<TreeEntry>) {
            for (entry in entries) {
                if (entry.isFolder) {
                    assertEquals("no number", "", entry.id.split(",")[2])
                    check(tree.children(entry.id)!!)
                    continue
                }
                val chosen = tree.select(entry.id)!!
                val first = QueueNumbers.first(chosen.songs.map { it.mediaId })
                assertEquals(entry.title, if (entry.song == null) first - 1 else first + chosen.startAt, entry.number)
                assertEquals("a number stands for one song", entry.title, numbers.getOrPut(entry.number) { entry.title })
            }
        }
        check(tree.open())
        assertTrue(numbers.size > 10)
    }

    @Test
    fun `choosing a song plays its album from there`() {
        assertTrue("Dookie – Green Day" in tree.titles("Albums"))
        val chump = tree.choose("Chump", "Albums", "Dookie – Green Day")
        assertEquals(listOf("Burnout", "Chump"), chump.titles())
        assertEquals(1, chump.startAt)
    }

    @Test
    fun `a song that is in a playlist twice plays from the right place`() {
        val entries = tree.open("Playlists", "Mix")
        assertEquals(listOf("Chump", "loose", "Chump", "Shuffle"), entries.map { it.title })
        assertEquals(listOf(0, 1, 2), entries.dropLast(1).map { tree.select(it.id)!!.startAt })
    }

    @Test
    fun `folders start below what they all have in common`() {
        assertEquals(listOf("loose", "AC⚡DC & co", "Green Day", "Shuffle"), tree.titles("Folders"))
        assertEquals(listOf("Shuffle", "Dookie", "Nimrod"), tree.titles("Folders", "Green Day"))
        val all = tree.choose("Shuffle", "Folders", "Green Day")
        assertTrue(all.isShuffled)
        assertEquals(setOf("Burnout", "Chump", "Redundant"), all.titles().toSet())
        assertEquals("only what's in the folder itself", listOf("loose"), tree.choose("loose", "Folders").titles())
    }

    @Test
    fun `IDs have no line breaks and lead to the same folder`() {
        fun check(tree: MusicTree, entries: List<TreeEntry>) {
            for (entry in entries) {
                assertFalse(entry.id, entry.id.contains('\n'))
                assertTrue(entry.id, MusicTree.has(entry.id))
                if (entry.isFolder) check(tree, tree.children(entry.id)!!) else assertTrue(tree.select(entry.id)!!.songs.isNotEmpty())
            }
        }
        check(tree, tree.open())
    }

    /** A BMW marked "Voodoo People" while "Cowgirl" played, as there was a "Shuffle" above them. */
    @Test
    fun `a song has the same place in its list as in the queue`() {
        val many = (1..400).map { song("Music/Many/%03d.mp3".format(it), "Someone", "Big") } + song("Music/Many/More/x.mp3", "Someone", "More")
        for (tree in listOf(tree, MusicTree(MusicLibrary(many), { emptyList() }, texts::getValue))) {
            fun check(entries: List<TreeEntry>) {
                entries.forEachIndexed { place, entry ->
                    if (entry.isFolder) check(tree.children(entry.id)!!)
                    if (entry.song == null) return@forEachIndexed
                    val chosen = tree.select(entry.id)!!
                    assertEquals(entry.title, place, chosen.startAt)
                    assertEquals(entry.song, chosen.songs[place])
                }
            }
            check(tree.open())
        }
    }

    /** What Qualcomm's Bluetooth does, in BrowsedMediaPlayer_ext.java. */
    @Test
    fun `a phone finds a name for every folder that a car is in`() {
        assertEquals(1, MusicTree.ROOT.split("/").size)
        fun check(entries: List<TreeEntry>) {
            for (folder in entries.filter { it.isFolder }) {
                assertFalse(folder.id, '/' in folder.id)
                val name = folder.id.split(",")[4]
                assertTrue(folder.id, name.isNotBlank() && folder.id.split(",").size == 5)
                if (folder.title.none { it in ",/\n" }) assertEquals(folder.title, name)
                check(tree.children(folder.id)!!)
            }
        }
        check(tree.open())
    }

    @Test
    fun `long lists are split, and still play as a whole`() {
        val songs = (1..400).map { song("Music/%03d.mp3".format(it), "Someone", "Big") }
        val big = MusicTree(MusicLibrary(songs), { emptyList() }, texts::getValue)
        assertEquals(listOf("Shuffle", "001 – 150", "151 – 300", "301 – 400"), big.titles("Songs"))
        val part = big.open("Songs", "151 – 300")
        assertEquals(150, part.size)
        assertEquals("151", part.first().title)
        val selection = big.select(part.first().id)!!
        assertEquals(400, selection.songs.size)
        assertEquals("151", selection.songs[selection.startAt].title)
    }

    @Test
    fun `a library that has changed doesn't play the wrong song`() {
        val chump = tree.open("Songs").first { it.title == "Chump" }
        val fewer = MusicTree(MusicLibrary(music.songs.filter { it.title != "Burnout" }), { emptyList() }, texts::getValue)
        val selection = fewer.select(chump.id)!!
        assertEquals("Chump", selection.songs[selection.startAt].title)
        val gone = MusicTree(MusicLibrary(listOf(titled("loose"))), { emptyList() }, texts::getValue)
        assertNull(gone.select(chump.id))
        assertNull(gone.children(tree.open("Artists").first().id))
    }

    @Test
    fun `nonsense from other apps is refused`() {
        for (id in listOf("", "song/1", "library:", "library:play", "library:play:songs", "library:%zz", "library:songs::x", "library:songs::-5")) {
            assertNull(id, tree.select(id))
        }
        for (id in listOf("library:nothing:", "library:songs::-5", "library:songs::99", "library:songs::x")) assertNull(id, tree.children(id))
        assertNull(tree.children("song/1"))
        assertFalse(MusicTree.has("song/1"))
    }
}
