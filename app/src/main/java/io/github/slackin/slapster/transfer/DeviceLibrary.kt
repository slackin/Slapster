package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.forEachAtOnce
import io.github.slackin.slapster.source.SourceEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val FOLDERS_READ_AT_ONCE = 4

/** Everything in the download folder, as it was when first looked at. */
class DeviceLibrary(private val root: TargetFolder) {
    private val mutex = Mutex()
    private var index: DeviceIndex? = null

    fun folder(path: List<String>): TargetFolder? =
        path.fold(root as TargetFolder?) { folder, name -> folder?.existingFolder(name) }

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

    /** Reads the whole download folder the first time. */
    suspend fun index(): DeviceIndex = mutex.withLock { index ?: DeviceIndex.read(root).also { index = it } }
}

/** Finds files anywhere in the download folder by name and size. */
class DeviceIndex private constructor(private val places: Map<Key, List<List<String>>>) {
    private data class Key(val name: String, val sizeBytes: Long?)

    /** Paths of the folders that have this file. */
    fun find(file: SourceEntry): List<List<String>> =
        places[Key(safeFileName(file.name).lowercase(), file.sizeBytes)].orEmpty()

    companion object {
        suspend fun read(root: TargetFolder): DeviceIndex {
            val places = mutableMapOf<Key, MutableList<List<String>>>()
            var level = listOf(emptyList<String>() to root)
            repeat(MAX_DEPTH) {
                val next = mutableListOf<Pair<List<String>, TargetFolder>>()
                level.forEachAtOnce(FOLDERS_READ_AT_ONCE) { (path, folder) ->
                    currentCoroutineContext().ensureActive()
                    val (folders, files) = folder.entries().partition { it.isFolder }
                    val opened = folders
                        .filterNot { it.name.startsWith(".") }
                        .mapNotNull { entry -> folder.existingFolder(entry.name)?.let { path + entry.name to it } }
                    synchronized(places) {
                        next += opened
                        files.forEach { places.getOrPut(Key(it.name.lowercase(), it.sizeBytes)) { mutableListOf() } += path }
                    }
                }
                level = next
            }
            return DeviceIndex(places)
        }
    }
}
