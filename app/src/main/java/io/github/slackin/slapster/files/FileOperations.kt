package io.github.slackin.slapster.files

import io.github.slackin.slapster.transfer.DeviceFolder
import io.github.slackin.slapster.transfer.StorageException
import io.github.slackin.slapster.transfer.TargetEntry
import io.github.slackin.slapster.transfer.safeFileName
import java.io.DataInputStream
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val BUFFER_SIZE = 256 * 1024

/** What to do with something whose name is already taken. Nothing is ever replaced. */
enum class OnConflict {
    SKIP,

    /** The new one gets a number, like "Song (2).mp3". */
    KEEP_BOTH,

    /** Folders with the same name become one. Files in them are both kept, unless they are the same. */
    COMBINE,
}

data class FileProgress(val filesDone: Int = 0, val filesTotal: Int = 0, val bytesDone: Long = 0, val bytesTotal: Long = 0) {
    val fraction: Float
        get() = when {
            bytesTotal > 0 -> bytesDone.toFloat() / bytesTotal
            filesTotal > 0 -> filesDone.toFloat() / filesTotal
            else -> 0f
        }
}

/** How many of the chosen files and folders were handled, or left where they were. */
data class FileSummary(val done: Int = 0, val skipped: Int = 0)

data class FileCount(val files: Int = 0, val bytes: Long = 0) {
    operator fun plus(other: FileCount) = FileCount(files + other.files, bytes + other.bytes)
}

/** Whether [folder] is [name] in this folder, or somewhere inside it. */
fun DeviceFolder.holds(name: String, folder: DeviceFolder): Boolean {
    val own = existingFolder(name)?.id ?: return false
    return folder.id == own || folder.id.startsWith(own.trimEnd('/') + "/")
}

/** Counts everything in the files and folders called [names]. */
suspend fun DeviceFolder.count(names: Collection<String>): FileCount {
    var count = FileCount()
    for (name in names) {
        currentCoroutineContext().ensureActive()
        val entry = find(name) ?: continue
        count += if (entry.isFolder) {
            existingFolder(name)?.let { folder -> folder.count(folder.entries().map { it.name }) } ?: FileCount()
        } else {
            FileCount(1, entry.sizeBytes)
        }
    }
    return count
}

/** [name], or with a number if that is taken. */
internal fun DeviceFolder.freeName(name: String, isFolder: Boolean): String {
    if (find(name) == null) return name
    val dot = name.lastIndexOf('.').takeIf { it > 0 && !isFolder } ?: name.length
    return generateSequence(2) { it + 1 }
        .map { "${name.take(dot)} ($it)${name.drop(dot)}" }
        .first { find(it) == null }
}

/** Moves, copies and deletes files on the device. Use an object only once. */
class FileOperations(private val onProgress: (FileProgress) -> Unit = {}) {
    private var progress = FileProgress()

    /** False once moving without copying has failed, which it does between two storages. */
    private var canMoveFast = true

    suspend fun delete(folder: DeviceFolder, names: List<String>): FileSummary {
        advance { it.copy(filesTotal = names.size) }
        for (name in names) {
            currentCoroutineContext().ensureActive()
            folder.delete(name)
            advance { it.copy(filesDone = it.filesDone + 1) }
        }
        return FileSummary(done = names.size)
    }

    /**
     * Moves or copies [names] from one folder to another. What is moved is only
     * deleted from [source] after a complete copy of it is in [target].
     */
    suspend fun transfer(
        source: DeviceFolder,
        names: List<String>,
        target: DeviceFolder,
        isMove: Boolean,
        onConflict: OnConflict,
    ): FileSummary {
        val isSameFolder = source.id == target.id
        var summary = FileSummary()
        val toCopy = mutableListOf<TargetEntry>()
        val toCombine = mutableSetOf<String>()
        for (name in names) {
            currentCoroutineContext().ensureActive()
            val entry = source.find(name)
            val taken = target.find(name)
            when {
                entry == null || source.holds(name, target) || (isMove && isSameFolder) ->
                    summary = summary.copy(skipped = summary.skipped + 1)
                // Within one storage this takes no time, whatever the size.
                taken == null && isMove && moveFast(source, name, target) ->
                    summary = summary.copy(done = summary.done + 1)
                taken != null && onConflict == OnConflict.SKIP && !isSameFolder ->
                    summary = summary.copy(skipped = summary.skipped + 1)
                else -> {
                    toCopy += entry
                    // A folder can't be combined with itself, or with one that it is in.
                    val canCombine = taken?.isFolder == true && entry.isFolder && !isSameFolder && !target.holds(name, source)
                    if (canCombine && onConflict == OnConflict.COMBINE) toCombine += name
                }
            }
        }
        if (toCopy.isEmpty()) return summary

        val total = source.count(toCopy.map { it.name })
        advance { it.copy(filesTotal = total.files, bytesTotal = total.bytes) }
        for ((name, isFolder) in toCopy) {
            // Only now, as an earlier one may have got the name.
            val newName = if (name in toCombine) name else target.freeName(safeFileName(name), isFolder)
            copy(source, name, target, newName, isMove)
            summary = summary.copy(done = summary.done + 1)
        }
        return summary
    }

    private suspend fun copy(source: DeviceFolder, name: String, target: DeviceFolder, newName: String, isMove: Boolean) {
        currentCoroutineContext().ensureActive()
        val folder = source.existingFolder(name)
        if (folder == null) {
            copyFile(source, source.find(name) ?: return, target, newName)
            if (isMove) source.delete(name)
            return
        }
        val newFolder = target.folder(newName)
        for (entry in folder.entries()) {
            val taken = newFolder.find(entry.name)
            if (taken == null && isMove && canMoveFast) {
                val count = folder.count(listOf(entry.name))
                if (moveFast(folder, entry.name, newFolder)) {
                    advance { it.copy(filesDone = it.filesDone + count.files, bytesDone = it.bytesDone + count.bytes) }
                    continue
                }
            }
            if (taken != null && isSameFile(folder, entry, newFolder, taken)) {
                if (isMove) folder.delete(entry.name)
                advance { it.copy(filesDone = it.filesDone + 1, bytesDone = it.bytesDone + entry.sizeBytes) }
                continue
            }
            val childName = when {
                taken == null -> newFolder.freeName(safeFileName(entry.name), entry.isFolder)
                taken.isFolder && entry.isFolder -> entry.name
                else -> newFolder.freeName(entry.name, entry.isFolder)
            }
            copy(folder, entry.name, newFolder, childName, isMove)
        }
        if (isMove) source.deleteIfEmpty(name)
    }

    /** Whether [copy] is a second file with all of the content of [file], so that one of them isn't needed. */
    private suspend fun isSameFile(
        folder: DeviceFolder,
        file: TargetEntry,
        other: DeviceFolder,
        copy: TargetEntry,
    ): Boolean {
        if (file.isFolder || copy.isFolder || file.sizeBytes != copy.sizeBytes) return false
        // They could be one and the same, and deleting it would leave nothing.
        if (!folder.hasUniqueId || !other.hasUniqueId || folder.id == other.id) return false
        val block = ByteArray(BUFFER_SIZE)
        val otherBlock = ByteArray(BUFFER_SIZE)
        try {
            DataInputStream(folder.openFile(file.name)).use { input ->
                DataInputStream(other.openFile(copy.name)).use { otherInput ->
                    var left = file.sizeBytes
                    while (left > 0) {
                        currentCoroutineContext().ensureActive()
                        val count = minOf(left, BUFFER_SIZE.toLong()).toInt()
                        input.readFully(block, 0, count)
                        otherInput.readFully(otherBlock, 0, count)
                        // Whatever is after a shorter last part is from the part before, which was the same.
                        if (!block.contentEquals(otherBlock)) return false
                        left -= count
                    }
                    return input.read() < 0 && otherInput.read() < 0
                }
            }
        } catch (_: IOException) {
            return false // Copying it will report what's wrong.
        }
    }

    private fun moveFast(source: DeviceFolder, name: String, target: DeviceFolder): Boolean {
        if (canMoveFast) canMoveFast = target.moveHere(source, name)
        return canMoveFast
    }

    private suspend fun copyFile(source: DeviceFolder, file: TargetEntry, target: DeviceFolder, newName: String) {
        target.writeFile(newName, file.sizeBytes) { output ->
            val buffer = ByteArray(BUFFER_SIZE)
            var copied = 0L
            source.openFile(file.name).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    copied += count
                    advance { it.copy(bytesDone = it.bytesDone + count) }
                }
            }
            // Before the copy gets its final name, which would make it look complete.
            if (copied != file.sizeBytes) throw StorageException()
        }
        if (target.find(newName)?.sizeBytes != file.sizeBytes) {
            target.delete(newName)
            throw StorageException()
        }
        advance { it.copy(filesDone = it.filesDone + 1) }
    }

    private fun advance(change: (FileProgress) -> FileProgress) {
        progress = change(progress)
        onProgress(progress)
    }
}
