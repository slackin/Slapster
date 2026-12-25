package io.github.slackin.slapster.files

import android.content.Context
import android.net.Uri
import io.github.slackin.slapster.transfer.DownloadService
import io.github.slackin.slapster.transfer.PickedFolder
import io.github.slackin.slapster.transfer.StorageException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Quicker jobs don't need a notification. */
private const val QUICK_MS = 700L
private const val PROGRESS_INTERVAL_NS = 200_000_000L

/** A folder that the app may use, by the way to it from a folder that the user picked. */
data class FilePath(val location: Uri, val names: List<String> = emptyList()) {
    operator fun plus(name: String) = copy(names = names + name)
    val parent: FilePath? get() = if (names.isEmpty()) null else copy(names = names.dropLast(1))
}

fun FilePath.open(context: Context): PickedFolder =
    names.fold(PickedFolder.open(context.contentResolver, location) as PickedFolder?) { folder, name ->
        folder?.existingFolder(name)
    } ?: throw StorageException()

sealed interface FileJob {
    val names: List<String>

    data class Delete(val folder: FilePath, override val names: List<String>) : FileJob
    data class Transfer(
        val source: FilePath,
        override val names: List<String>,
        val target: FilePath,
        val isMove: Boolean,
        val onConflict: OnConflict,
    ) : FileJob
}

sealed interface FileJobState {
    val job: FileJob

    data class Running(override val job: FileJob, val progress: FileProgress = FileProgress()) : FileJobState
    data class Finished(override val job: FileJob, val summary: FileSummary) : FileJobState
    data class Failed(override val job: FileJob, val isFull: Boolean) : FileJobState
    data class Cancelled(override val job: FileJob) : FileJobState
}

/** Does one job at a time, also after the screen that started it is closed. */
class FileJobs(private val context: Context, private val background: CoroutineScope) {
    private val _state = MutableStateFlow<FileJobState?>(null)
    val state = _state.asStateFlow()
    private var running: Job? = null

    /** Returns false if another job is still running. */
    @Synchronized
    fun start(job: FileJob): Boolean {
        if (running?.isActive == true) return false
        _state.value = FileJobState.Running(job)
        val work = background.launch {
            _state.value = try {
                FileJobState.Finished(job, perform(job))
            } catch (e: StorageException) {
                FileJobState.Failed(job, e.isFull)
            }
        }
        work.invokeOnCompletion { if (work.isCancelled) _state.value = FileJobState.Cancelled(job) }
        running = work
        background.launch {
            delay(QUICK_MS)
            if (work.isActive) withContext(Dispatchers.Main) { keepAwake() }
        }
        return true
    }

    /** Forgets how the last job ended. */
    @Synchronized
    fun dismiss() {
        if (running?.isActive != true) _state.value = null
    }

    fun cancel() {
        running?.cancel()
    }

    suspend fun waitUntilDone() {
        state.first { it !is FileJobState.Running }
    }

    private fun keepAwake() = try {
        DownloadService.start(context)
    } catch (_: IllegalStateException) {
        // The app was left at once. Android usually still lets it finish.
    }

    private suspend fun perform(job: FileJob): FileSummary {
        var lastReport = 0L
        val operations = FileOperations { progress ->
            val now = System.nanoTime()
            if (now - lastReport > PROGRESS_INTERVAL_NS) {
                lastReport = now
                _state.value = FileJobState.Running(job, progress)
            }
        }
        return when (job) {
            is FileJob.Delete -> operations.delete(job.folder.open(context), job.names)
            is FileJob.Transfer -> {
                val source = job.source.open(context)
                // The same object, so that both see each other's changes.
                val target = if (job.source == job.target) source else job.target.open(context)
                operations.transfer(source, job.names, target, job.isMove, job.onConflict)
            }
        }
    }
}
