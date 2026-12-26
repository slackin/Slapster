package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.forEachAtOnce
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.isMusic
import io.github.slackin.slapster.source.isPlaylistFile
import io.github.slackin.slapster.source.isVideo
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** How much of something on the server is already on this device. */
enum class OnDevice { NONE, SOME, ALL }

/** Where an entry's copy on this device is, and how complete it is. */
data class DeviceCopy(
    val amount: OnDevice,
    /** True if it isn't where downloading it would put it. */
    val isElsewhere: Boolean = false,
    /**
     * For a copy elsewhere, the folder that a file is in or that a folder's
     * contents are in. Null if they are spread out or arranged differently.
     */
    val folder: DevicePlace? = null,
)

/** Whether this folder has the same file, going by its name and size. */
fun TargetFolder.has(file: SourceEntry): Boolean {
    val existing = find(safeFileName(file.name)) ?: return false
    // Some DLNA servers don't say how big a file is.
    return !existing.isFolder && (file.sizeBytes == null || existing.sizeBytes == file.sizeBytes)
}

/**
 * Compares folders on the server with their downloaded copies. It reads as
 * little as it can: nothing below folders that aren't on the device, and no
 * further than needed to know that a folder is incomplete.
 *
 * [list] lists a folder on the server and may throw [SourceException].
 */
class DeviceComparison(private val list: suspend (folderId: String) -> List<SourceEntry>) {
    /** Compares the contents of a server folder with [copy], or null if it isn't on the device. */
    suspend fun compare(folderId: String, copy: TargetFolder?): OnDevice =
        if (copy == null) OnDevice.NONE else compare(folderId, copy, depth = 1)

    private suspend fun compare(folderId: String, copy: TargetFolder, depth: Int): OnDevice {
        val (folders, files) = (listReadable(folderId) ?: return OnDevice.NONE).partition { it.isFolder }

        // Of files whose names become the same here, only the first gets downloaded.
        val expected = files.distinctBy { safeFileName(it.name).lowercase() }
        // An album is still complete after the user deleted a playlist that came with it.
        // A folder with nothing but playlists needs them all.
        val isAlbum = folders.isNotEmpty() || files.any { !isPlaylistFile(it.name) }
        val needed = expected.filterNot { isAlbum && isPlaylistFile(it.name) }
        var hasSome = expected.any(copy::has)
        var lacksSome = !needed.all(copy::has)

        for (folder in folders) {
            if (hasSome && lacksSome) break
            val subfolder = copy.existingFolder(safeFileName(folder.name))
            val result = if (subfolder == null || depth >= MAX_DEPTH) {
                OnDevice.NONE
            } else {
                compare(folder.id, subfolder, depth + 1)
            }
            if (result != OnDevice.NONE) hasSome = true
            // Empty folders aren't downloaded, so they don't count as missing.
            if (result == OnDevice.SOME) lacksSome = true
            if (result == OnDevice.NONE && !lacksSome) lacksSome = hasFiles(folder.id, depth + 1)
        }
        return when {
            !hasSome -> OnDevice.NONE
            lacksSome -> OnDevice.SOME
            else -> OnDevice.ALL
        }
    }

    private suspend fun hasFiles(folderId: String, depth: Int): Boolean {
        // If it can't be read, it can't be called complete either.
        val entries = listReadable(folderId) ?: return true
        if (depth >= MAX_DEPTH || entries.any { !it.isFolder }) return true
        return entries.any { hasFiles(it.id, depth + 1) }
    }

    private suspend fun listReadable(folderId: String): List<SourceEntry>? {
        currentCoroutineContext().ensureActive()
        return try {
            list(folderId)
        } catch (e: SourceException) {
            if (e.isAboutOneItem) null else throw e
        }
    }
}

private const val FOLDERS_CHECKED_AT_ONCE = 4

/** Looking for a folder elsewhere means reading all of it on the server, so huge ones are left out. */
private const val MAX_FOLDERS_READ = 100

/**
 * Finds the entries of a server folder on this device: first where downloading
 * would put them, then anywhere in the folders that the user picked.
 *
 * In the usual place, a folder is complete when nothing is left to download.
 * Elsewhere, only its music counts, or its videos if it has no music, because
 * people who arrange their own files often leave out covers and playlists.
 */
class DeviceCheck(
    private val library: DeviceLibrary,
    private val list: suspend (folderId: String) -> List<SourceEntry>,
    /** The folder a file goes in, or that a folder's contents go in. */
    private val destinationOf: (SourceEntry) -> List<String>,
    /** Gets results by entry ID, as soon as they're known. */
    private val onResult: suspend (Map<String, DeviceCopy>) -> Unit,
) {
    private class Media(val file: SourceEntry, val folder: List<String>)

    suspend fun check(entries: List<SourceEntry>) {
        val (folders, files) = entries.partition { it.isFolder }
        val complete = DeviceCopy(OnDevice.ALL)
        val (present, missing) = files.partition { library.folder(destinationOf(it))?.has(it) == true }
        onResult(present.associate { it.id to complete })

        val comparison = DeviceComparison(list)
        val incomplete = mutableListOf<Pair<SourceEntry, OnDevice>>()
        folders.forEachAtOnce(FOLDERS_CHECKED_AT_ONCE) { folder ->
            val amount = comparison.compare(folder.id, library.folder(destinationOf(folder)))
            if (amount == OnDevice.ALL) {
                onResult(mapOf(folder.id to complete))
            } else {
                synchronized(incomplete) { incomplete += folder to amount }
            }
        }

        if (missing.isEmpty() && incomplete.isEmpty()) return
        val index = library.index()
        onResult(
            missing.associate { file ->
                val place = index.find(file).firstOrNull()
                file.id to DeviceCopy(if (place == null) OnDevice.NONE else OnDevice.ALL, place != null, place)
            },
        )
        incomplete.forEachAtOnce(FOLDERS_CHECKED_AT_ONCE) { (folder, amount) ->
            onResult(mapOf(folder.id to (findElsewhere(folder, amount, index) ?: DeviceCopy(amount))))
        }
    }

    /** Null if there is nothing better than the [usual] place, where this much of it was found. */
    private suspend fun findElsewhere(folder: SourceEntry, usual: OnDevice, index: DeviceIndex): DeviceCopy? {
        val media = mediaIn(folder) ?: return null
        val places = media.map { index.find(it.file) }
        val found = places.count { it.isNotEmpty() }
        if (found == 0) return null

        // Where the whole folder must be for a file to be in this place.
        val roots = media.zip(places).flatMap { (file, folders) ->
            folders.filter { it.path.endsWith(file.folder) }
                .map { it.copy(path = it.path.dropLast(file.folder.size)) }
                .distinct()
        }
        val root = roots.groupingBy { it }.eachCount().entries.firstOrNull { it.value == found }?.key
        val isUsualPlace = root != null && root.location == null &&
            root.path.lowercase() == destinationOf(folder).lowercase()
        val amount = if (found == media.size) OnDevice.ALL else OnDevice.SOME
        if (isUsualPlace || (amount == OnDevice.SOME && usual == OnDevice.SOME)) return null
        return DeviceCopy(amount, isElsewhere = true, root)
    }

    /**
     * All music below [folder], or all videos if there is no music. Null if there are
     * too many folders or some can't be read.
     */
    private suspend fun mediaIn(folder: SourceEntry): List<Media>? {
        val media = mutableListOf<Media>()
        val waiting = ArrayDeque(listOf(folder.id to emptyList<String>()))
        var read = 0
        while (waiting.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            if (++read > MAX_FOLDERS_READ) return null
            val (id, path) = waiting.removeFirst()
            val entries = try {
                list(id)
            } catch (e: SourceException) {
                if (e.isAboutOneItem) return null else throw e
            }
            for (entry in entries) {
                if (entry.isFolder) {
                    waiting += entry.id to path + safeFileName(entry.name)
                } else if (entry.isMusic || entry.isVideo) {
                    media += Media(entry, path)
                }
            }
        }
        return media.filter { it.file.isMusic }.ifEmpty { media }
    }
}

private fun List<String>.lowercase() = map { it.lowercase() }

private fun List<String>.endsWith(end: List<String>) = takeLast(end.size).lowercase() == end.lowercase()
