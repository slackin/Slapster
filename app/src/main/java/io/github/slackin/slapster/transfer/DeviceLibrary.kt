package io.github.slackin.slapster.transfer

import android.content.ContentResolver
import io.github.slackin.slapster.Settings
import io.github.slackin.slapster.forEachAtOnce
import io.github.slackin.slapster.source.SourceEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val FOLDERS_READ_AT_ONCE = 4

/** A folder on this device that has something from the server in it. */
data class DevicePlace(
    val path: List<String>,
    /** Which of the other folders in [DeviceLibrary] the path starts in. Null for the save folder. */
    val location: String? = null,
)

/** Everything in the folders that the user picked, as it was when first looked at. */
class DeviceLibrary(
    /** Where downloads go. Null if the user hasn't chosen that yet. */
    private val saveFolder: DeviceFolder?,
    /** Other folders to look in, by the name to use in [DevicePlace.location]. */
    private val others: Map<String, DeviceFolder> = emptyMap(),
) {
    private val mutex = Mutex()
    private var index: DeviceIndex? = null

    /** Opens a folder inside the save folder. */
    fun folder(path: List<String>): TargetFolder? =
        path.fold(saveFolder) { folder, name -> folder?.existingFolder(name) }

    /**
     * Names of the folders in [path], in order. Includes those on the way to
     * [planned] paths, which waiting downloads haven't created yet.
     */
    fun foldersIn(path: List<String>, planned: List<List<String>>): List<String> {
        val existing = folder(path)?.entries().orEmpty()
            .filter { it.isFolder && !it.name.startsWith(".") }
            .map { it.name }
        val coming = planned.filter { it.size > path.size && it.take(path.size) == path }.map { it[path.size] }
        return (existing + coming).distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    }

    /** As much of [path] as exists, or will once downloads to [planned] paths are done. */
    fun existingPart(path: List<String>, planned: List<List<String>>): List<String> =
        generateSequence(path) { it.dropLast(1) }
            .first { part -> part.isEmpty() || folder(part) != null || planned.any { it.take(part.size) == part } }

    /** Reads all folders completely the first time. */
    suspend fun index(): DeviceIndex =
        mutex.withLock { index ?: DeviceIndex.read(saveFolder, others).also { index = it } }

    companion object {
        /** Null if the user hasn't picked any folder yet. */
        fun open(resolver: ContentResolver, settings: Settings): DeviceLibrary? {
            val saveFolder = settings.downloadFolder
            val folders = settings.locations.associateWith { PickedFolder.open(resolver, it) }
            if (folders.isEmpty()) return null
            return DeviceLibrary(folders[saveFolder], (folders - saveFolder).mapKeys { (uri, _) -> uri.toString() })
        }
    }
}

/** Finds files anywhere in the user's folders by name and size. */
class DeviceIndex private constructor(private val places: Map<Key, List<DevicePlace>>) {
    private data class Key(val name: String, val sizeBytes: Long?)

    /** The folders that have this file, starting with those in the save folder. */
    fun find(file: SourceEntry): List<DevicePlace> =
        places[Key(safeFileName(file.name).lowercase(), file.sizeBytes)].orEmpty()

    private class Reader {
        val places = mutableMapOf<Key, MutableList<DevicePlace>>()

        /** IDs of the folders read so far, because the user can also pick a folder inside another one. */
        private val seen = mutableSetOf<String>()

        suspend fun read(root: DeviceFolder, location: String?) {
            if (!seen.add(root.id)) return
            var level = listOf(DevicePlace(emptyList(), location) to root)
            repeat(MAX_DEPTH) {
                val next = mutableListOf<Pair<DevicePlace, DeviceFolder>>()
                level.forEachAtOnce(FOLDERS_READ_AT_ONCE) { (place, folder) ->
                    currentCoroutineContext().ensureActive()
                    val (folders, files) = folder.entries().partition { it.isFolder }
                    val opened = folders
                        .filterNot { it.name.startsWith(".") }
                        .mapNotNull { entry ->
                            folder.existingFolder(entry.name)?.let { place.copy(path = place.path + entry.name) to it }
                        }
                    synchronized(places) {
                        next += opened.filter { (_, subfolder) -> seen.add(subfolder.id) }
                        files.forEach { places.getOrPut(Key(it.name.lowercase(), it.sizeBytes)) { mutableListOf() } += place }
                    }
                }
                level = next
            }
        }
    }

    companion object {
        suspend fun read(saveFolder: DeviceFolder?, others: Map<String, DeviceFolder>): DeviceIndex {
            val reader = Reader()
            if (saveFolder != null) reader.read(saveFolder, location = null)
            for ((location, folder) in others) {
                try {
                    reader.read(folder, location)
                } catch (_: StorageException) {
                    // Its SD card may be out. The other folders still count.
                }
            }
            return DeviceIndex(reader.places)
        }
    }
}
