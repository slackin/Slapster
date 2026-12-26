package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.forEachAtOnce
import io.github.slackin.slapster.source.MusicSource
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.SourceException.Reason
import io.github.slackin.slapster.source.isMusic
import io.github.slackin.slapster.source.isVideo
import java.io.OutputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

data class DownloadProgress(
    val filesDone: Int,
    val filesTotal: Int,
    val bytesDone: Long,
    val bytesTotal: Long,
)

data class DownloadSummary(
    val downloaded: Int = 0,
    val alreadyThere: Int = 0,
    /** Left alone because a different file with the same name was there. */
    val keptExisting: Int = 0,
    val unreadable: Int = 0,
)

private const val BUFFER_SIZE = 256 * 1024
private const val PROGRESS_INTERVAL_NS = 250_000_000L

/** Stops at this depth in case a folder on the server links back to its parent. */
internal const val MAX_DEPTH = 32

private val defaultRetryDelays = listOf(2.seconds, 5.seconds, 15.seconds, 30.seconds)

/** Small files are mostly waiting, for the server or the SD card, so several are copied at once. */
private const val FILES_AT_ONCE = 4

/**
 * Copies a file or a whole folder from [source] into [target]. It never replaces
 * or deletes existing files. Network dropouts are retried, continuing where the
 * file stopped; other problems with single files are counted and skipped.
 */
class Downloader(
    private val source: MusicSource,
    private val target: TargetFolder,
    private val retryDelays: List<Duration> = defaultRetryDelays,
    private val onProgress: (DownloadProgress) -> Unit,
) {
    private class PlannedFile(val entry: SourceEntry, val folder: List<String>, val name: String) {
        val path = pathOf(folder, name)

        /** The folders that it is in, starting with [root]. */
        fun foldersFrom(root: List<String>) = (root.size..folder.size).map(folder::take)
    }

    private val files = mutableListOf<PlannedFile>()
    private val plannedPaths = mutableSetOf<String>()
    private val openFolders = mutableMapOf<List<String>, TargetFolder>()

    // Everything below is guarded by `this`.
    private var summary = DownloadSummary()
    internal var progress = DownloadProgress(0, 0, 0, 0)
        private set
    private var lastReport = System.nanoTime() - PROGRESS_INTERVAL_NS

    /**
     * [destination] is the folder path under [target] for the file, or for a folder's
     * contents. With an [index] of the device, what a folder has that is already
     * somewhere else on the device is left out.
     */
    suspend fun download(entry: SourceEntry, destination: List<String>, index: DeviceIndex? = null): DownloadSummary {
        if (entry.isFolder) {
            planFolder(retrying { source.list(entry.id) }, destination, depth = 1)
            if (index != null) leaveOutCopies(index, destination)
        } else {
            planFile(entry, destination)
        }
        return downloadPlanned()
    }

    /** Copies only these files. */
    suspend fun download(files: List<FileToDownload>): DownloadSummary {
        files.forEach { planFile(it.entry, it.destination) }
        return downloadPlanned()
    }

    private suspend fun downloadPlanned(): DownloadSummary {
        advance { it.copy(filesTotal = files.size, bytesTotal = files.sumOf { file -> file.entry.sizeBytes ?: 0 }) }

        files.forEachAtOnce(FILES_AT_ONCE, ::downloadFile)
        return synchronized(this) { summary }
    }

    /** Different names on the server can become the same one here, so only the first is kept. */
    private fun planFile(entry: SourceEntry, folder: List<String>) {
        val name = safeFileName(entry.name)
        if (plannedPaths.add(pathOf(folder, name))) {
            files += PlannedFile(entry, folder, name)
        } else {
            count { it.copy(keptExisting = it.keptExisting + 1) }
        }
    }

    /**
     * Leaves out music and videos that are somewhere else, for example because the user
     * moved an album. If that's all of an album, its cover and the like are left out too.
     */
    private fun leaveOutCopies(index: DeviceIndex, root: List<String>) {
        val media = files.filter { it.entry.isMusic || it.entry.isVideo }
        val candidates = media.flatMap { file ->
            val (inTarget, others) = index.find(file.entry).partition { it.location == null }
            val paths = inTarget.associateBy { pathOf(it.path, file.name) }
            // What is where one of these files belongs is that file, and no copy of another.
            if (file.path in paths) emptyList() else (others + (paths - plannedPaths).values).map { it to file }
        }
        // Albums can share a song. A copy only counts for the album that most of its folder is from.
        val matches = candidates.groupingBy { (place, file) -> place to file.folder }.eachCount()
        val copies = candidates.groupBy { (place, file) -> place to file.name.lowercase() }.values
            .map { claims -> claims.maxBy { (place, file) -> matches.getValue(place to file.folder) }.second }
            .toSet()
        val foldersInUse = (media - copies).flatMap { it.foldersFrom(root) }.toSet()
        val foldersElsewhere = copies.flatMap { it.foldersFrom(root) }.toSet() - foldersInUse
        files.removeAll { file -> file in copies || file.foldersFrom(root).any { it in foldersElsewhere } }
        count { it.copy(alreadyThere = it.alreadyThere + copies.size) }
    }

    private suspend fun planFolder(entries: List<SourceEntry>, folder: List<String>, depth: Int) {
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            if (!entry.isFolder) {
                planFile(entry, folder)
                continue
            }
            val children = try {
                if (depth >= MAX_DEPTH) throw SourceException(Reason.SERVER_ERROR)
                retrying { source.list(entry.id) }
            } catch (e: SourceException) {
                if (!e.isAboutOneItem) throw e
                count { it.copy(unreadable = it.unreadable + 1) }
                continue
            }
            planFolder(children, folder + safeFileName(entry.name), depth + 1)
        }
    }

    private suspend fun downloadFile(file: PlannedFile) {
        val folder = openFolder(file.folder)
        val size = file.entry.sizeBytes ?: 0
        val existing = folder.find(file.name)
        var written = 0L
        when {
            existing == null -> try {
                folder.writeFile(file.name, size) { output ->
                    copy(file.entry, output) { count ->
                        written += count
                        advance { it.copy(bytesDone = it.bytesDone + count) }
                    }
                }
                count { it.copy(downloaded = it.downloaded + 1) }
            } catch (e: SourceException) {
                if (!e.isAboutOneItem) throw e
                count { it.copy(unreadable = it.unreadable + 1) }
            }
            folder.has(file.entry) ->
                count { it.copy(alreadyThere = it.alreadyThere + 1) }
            else -> count { it.copy(keptExisting = it.keptExisting + 1) }
        }
        // A skipped file counts as done too.
        advance { it.copy(filesDone = it.filesDone + 1, bytesDone = it.bytesDone + size - written) }
    }

    private fun openFolder(path: List<String>): TargetFolder = synchronized(openFolders) {
        if (path.isEmpty()) {
            target
        } else {
            openFolders[path]
                ?: openFolder(path.dropLast(1)).folder(path.last()).also { openFolders[path] = it }
        }
    }

    private suspend fun copy(entry: SourceEntry, output: OutputStream, onWritten: (Int) -> Unit) {
        val buffer = ByteArray(BUFFER_SIZE)
        var written = 0L
        var failures = 0
        while (true) {
            try {
                source.open(entry.id, offset = written).use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        written += count
                        failures = 0
                        onWritten(count)
                    }
                }
                break
            } catch (e: SourceException) {
                if (e.reason != Reason.UNREACHABLE || failures == retryDelays.size) throw e
                delay(retryDelays[failures++])
            }
        }
        if (entry.sizeBytes != null && written != entry.sizeBytes) throw SourceException(Reason.FILE_CHANGED)
    }

    private suspend fun <T> retrying(action: suspend () -> T): T {
        for (wait in retryDelays) {
            try {
                return action()
            } catch (e: SourceException) {
                if (e.reason != Reason.UNREACHABLE) throw e
            }
            delay(wait)
        }
        return action()
    }

    @Synchronized
    private fun count(change: (DownloadSummary) -> DownloadSummary) {
        summary = change(summary)
    }

    @Synchronized
    private fun advance(change: (DownloadProgress) -> DownloadProgress) {
        progress = change(progress)
        val now = System.nanoTime()
        if (now - lastReport < PROGRESS_INTERVAL_NS) return
        lastReport = now
        onProgress(progress)
    }
}

/** For comparing, as names ignore case on SD cards. */
private fun pathOf(folder: List<String>, name: String) = (folder + name).joinToString("/").lowercase()
