package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.Folder
import io.github.slackin.slapster.downloadPath
import io.github.slackin.slapster.source.SourceEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceCheckTest {
    private fun song(size: Int) = ByteArray(size)

    private val source = FakeSource(
        mapOf(
            "Music/Dookie/1.mp3" to song(1),
            "Music/Dookie/2.mp3" to song(2),
            "Music/Dookie/cover.jpg" to song(3),
            "Music/Live/CD1/1.mp3" to song(11),
            "Music/Live/CD2/1.mp3" to song(12),
            "Music/loose.mp3" to song(20),
            "Music/Film/film.mkv" to song(30),
            "Music/Film/film.jpg" to song(31),
        ),
    )
    private val device = FakeFolder()

    private fun put(path: String, size: Int, root: FakeFolder = device) {
        val names = path.split('/')
        names.dropLast(1).fold(root) { folder, name -> folder.folder(name) }.files[names.last()] = song(size)
    }

    /** What's known about each entry of the Music share. */
    private suspend fun check(library: DeviceLibrary = DeviceLibrary(device)): Map<String, DeviceCopy> {
        val results = mutableMapOf<String, DeviceCopy>()
        val share = listOf(Folder("Music", "Music"))
        DeviceCheck(
            library,
            { source.list(it) },
            destinationOf = { downloadPath(it, share, null) },
            onResult = { results += it },
        ).check(source.list("Music"))
        return results.mapKeys { it.key.removePrefix("Music/") }
    }

    private val nowhere = DeviceCopy(OnDevice.NONE)
    private fun elsewhere(amount: OnDevice, vararg folder: String) = DeviceCopy(amount, true, DevicePlace(folder.toList()))

    @Test
    fun `nothing on the device`() = runTest {
        put("Other/x.mp3", 99)
        assertEquals(mapOf("Dookie" to nowhere, "Live" to nowhere, "Film" to nowhere, "loose.mp3" to nowhere), check())
    }

    @Test
    fun `an album in an artist folder is found without its cover`() = runTest {
        put("Green Day/Dookie/1.mp3", 1)
        put("Green Day/Dookie/2.mp3", 2)
        assertEquals(elsewhere(OnDevice.ALL, "Green Day", "Dookie"), check()["Dookie"])
    }

    @Test
    fun `a renamed album with discs is found as a whole`() = runTest {
        put("Green Day/Live 1994/cd1/1.mp3", 11)
        assertEquals(elsewhere(OnDevice.SOME, "Green Day", "Live 1994"), check()["Live"])
        put("Green Day/Live 1994/cd2/1.mp3", 12)
        assertEquals(elsewhere(OnDevice.ALL, "Green Day", "Live 1994"), check()["Live"])
    }

    @Test
    fun `scattered songs count, but not as one place`() = runTest {
        put("A/1.mp3", 1)
        put("B/2.mp3", 2)
        put("Mix/loose.mp3", 20)
        val found = check()
        assertEquals(DeviceCopy(OnDevice.ALL, isElsewhere = true, folder = null), found["Dookie"])
        assertEquals(elsewhere(OnDevice.ALL, "Mix"), found["loose.mp3"])
    }

    @Test
    fun `the usual place wins and stays strict about covers`() = runTest {
        put("Dookie/1.mp3", 1)
        put("Dookie/2.mp3", 2)
        assertEquals(DeviceCopy(OnDevice.SOME), check()["Dookie"])
        put("Dookie/cover.jpg", 3)
        put("Green Day/Dookie/1.mp3", 1)
        assertEquals(DeviceCopy(OnDevice.ALL), check()["Dookie"])
    }

    @Test
    fun `a complete copy elsewhere beats a partial one in the usual place`() = runTest {
        put("Dookie/1.mp3", 1)
        put("Green Day/Dookie/1.mp3", 1)
        put("Green Day/Dookie/2.mp3", 2)
        assertEquals(elsewhere(OnDevice.ALL, "Green Day", "Dookie"), check()["Dookie"])
    }

    @Test
    fun `same name but another size isn't the same song`() = runTest {
        put("Green Day/Dookie/1.mp3", 7)
        put("Green Day/Dookie/cover.jpg", 3)
        assertEquals(nowhere, check()["Dookie"])
    }

    @Test
    fun `a film is found without its picture`() = runTest {
        put("Watched/Film/film.mkv", 30)
        assertEquals(elsewhere(OnDevice.ALL, "Watched", "Film"), check()["Film"])
    }

    @Test
    fun `other folders count too, also without a save folder`() = runTest {
        val phone = FakeFolder("phone:music", "phone")
        put("Green Day/Dookie/1.mp3", 1, phone)
        put("Green Day/Dookie/2.mp3", 2, phone)
        put("loose.mp3", 20, phone)
        for (saveFolder in listOf(device, null)) {
            val found = check(DeviceLibrary(saveFolder, mapOf("phone" to phone)))
            val dookie = DevicePlace(listOf("Green Day", "Dookie"), "phone")
            assertEquals(DeviceCopy(OnDevice.ALL, true, dookie), found["Dookie"])
            assertEquals(DeviceCopy(OnDevice.ALL, true, DevicePlace(emptyList(), "phone")), found["loose.mp3"])
            assertEquals(nowhere, found["Live"])
        }
    }

    @Test
    fun `an album at the usual path of another folder isn't in the usual place`() = runTest {
        val phone = FakeFolder("phone:music", "phone")
        put("Dookie/1.mp3", 1, phone)
        put("Dookie/2.mp3", 2, phone)
        val found = check(DeviceLibrary(device, mapOf("phone" to phone)))
        assertEquals(DeviceCopy(OnDevice.ALL, true, DevicePlace(listOf("Dookie"), "phone")), found["Dookie"])
    }

    @Test
    fun `a folder that is in another one is only read once`() = runTest {
        put("Punk/Dookie/1.mp3", 1)
        put("Punk/Dookie/2.mp3", 2)
        put("Mix/loose.mp3", 20)
        val punk = device.existingFolder("Punk")!!

        // The outer one is the save folder.
        var found = check(DeviceLibrary(device, mapOf("punk" to punk)))
        assertEquals(elsewhere(OnDevice.ALL, "Punk", "Dookie"), found["Dookie"])

        // The inner one is, which is where the album would be downloaded to.
        val library = DeviceLibrary(punk, mapOf("card" to device))
        put("Punk/Dookie/cover.jpg", 3)
        found = check(library)
        assertEquals(DeviceCopy(OnDevice.ALL), found["Dookie"])
        assertEquals(DeviceCopy(OnDevice.ALL, true, DevicePlace(listOf("Mix"), "card")), found["loose.mp3"])
        assertEquals(1, library.index().find(SourceEntry("", "1.mp3", isFolder = false, sizeBytes = 1)).size)
    }

    @Test
    fun `another folder that can't be read doesn't matter`() = runTest {
        put("Mix/loose.mp3", 20)
        val gone = object : DeviceFolder by FakeFolder("gone:", "gone") {
            override fun entries() = throw StorageException()
        }
        assertEquals(elsewhere(OnDevice.ALL, "Mix"), check(DeviceLibrary(device, mapOf("gone" to gone)))["loose.mp3"])
    }

    @Test
    fun `the folder chooser knows existing and coming folders`() {
        put("Green Day/Dookie/1.mp3", 1)
        put(".thumbnails/x", 1)
        val library = DeviceLibrary(device)
        val planned = listOf(listOf("Rancid", "Wolves"), listOf("green day", "Kerplunk"))
        assertEquals(listOf("Green Day", "Rancid"), library.foldersIn(emptyList(), planned))
        assertEquals(listOf("Wolves"), library.foldersIn(listOf("Rancid"), planned))
        assertEquals(listOf("Rancid"), library.existingPart(listOf("Rancid"), planned))
        assertEquals(emptyList<String>(), library.existingPart(listOf("Rancid"), emptyList()))
        assertEquals(listOf("Green Day"), library.existingPart(listOf("Green Day", "Gone", "Too"), planned))
    }

    @Test
    fun `huge folders are only checked in the usual place`() = runTest {
        val huge = FakeSource((1..150).associate { "Music/Huge/$it/$it.mp3" to song(it) })
        put("Elsewhere/1/1.mp3", 1)
        val results = mutableMapOf<String, DeviceCopy>()
        DeviceCheck(DeviceLibrary(device), { huge.list(it) }, { listOf(it.name) }, { results += it })
            .check(listOf(SourceEntry("Music/Huge", "Huge", isFolder = true)))
        assertEquals(nowhere, results["Music/Huge"])
    }
}
