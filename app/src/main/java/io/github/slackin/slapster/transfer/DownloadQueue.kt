package io.github.slackin.slapster.transfer

import android.content.Context
import androidx.annotation.StringRes
import io.github.slackin.slapster.R
import io.github.slackin.slapster.Settings
import io.github.slackin.slapster.discovery.LocalNetwork
import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.message
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.open
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.supervisorScope

data class DownloadRequest(
    val server: Server,
    val login: Login,
    val entry: SourceEntry,
    /** Folder path inside the download folder. See [Downloader.download]. */
    val destination: List<String>,
)

sealed interface DownloadStatus {
    data object Queued : DownloadStatus
    /** [progress] is null while finding out what there is to download. */
    data class Running(val progress: DownloadProgress? = null) : DownloadStatus
    data class Done(val summary: DownloadSummary) : DownloadStatus
    data class Failed(@param:StringRes val message: Int) : DownloadStatus
    data object Cancelled : DownloadStatus

    val isActive get() = this is Queued || this is Running
}

data class DownloadItem(
    val id: Long,
    val request: DownloadRequest,
    val status: DownloadStatus = DownloadStatus.Queued,
)

/**
 * Downloads one request at a time while [DownloadService] is running. The queue
 * lives in memory only; downloading a folder again skips the files already there.
 * Use from the main thread.
 */
class DownloadQueue(
    private val context: Context,
    private val settings: Settings,
    private val network: LocalNetwork,
) {
    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items = _items.asStateFlow()

    private var nextId = 0L
    private var running: Pair<Long, Deferred<DownloadStatus>>? = null

    fun add(request: DownloadRequest) {
        val isWaiting = _items.value.any {
            it.status.isActive && it.request.server == request.server && it.request.entry.id == request.entry.id
        }
        if (isWaiting) return
        _items.update { it + DownloadItem(nextId++, request) }
        DownloadService.start(context)
    }

    fun retry(id: Long) {
        setStatus(id, DownloadStatus.Queued)
        DownloadService.start(context)
    }

    fun cancel(id: Long) {
        setStatus(id, DownloadStatus.Cancelled)
        running?.takeIf { it.first == id }?.second?.cancel()
    }

    fun clearFinished() = _items.update { items -> items.filter { it.status.isActive } }

    /** Works through the queue and returns when it is empty. */
    suspend fun run() = supervisorScope {
        while (true) {
            val item = _items.value.firstOrNull { it.status == DownloadStatus.Queued } ?: break
            setStatus(item.id, DownloadStatus.Running())
            val download = async(Dispatchers.IO) { download(item) }
            running = item.id to download
            val status = try {
                download.await()
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive() // The whole queue was stopped.
                DownloadStatus.Cancelled
            } finally {
                running = null
            }
            setStatus(item.id, status)
        }
    }

    /** Marks everything unfinished as failed, so the user can retry it. */
    fun stopped() = _items.update { items ->
        items.map {
            if (it.status.isActive) it.copy(status = DownloadStatus.Failed(R.string.error_interrupted)) else it
        }
    }

    private suspend fun download(item: DownloadItem): DownloadStatus {
        val folder = settings.downloadFolder ?: return DownloadStatus.Failed(R.string.error_storage)
        val request = item.request
        return try {
            request.server.open(request.login, beforeConnect = { network.use() }).use { source ->
                val downloader = Downloader(source, PickedFolder.open(context.contentResolver, folder)) {
                    showProgress(item.id, it)
                }
                DownloadStatus.Done(downloader.download(request.entry, request.destination))
            }
        } catch (e: SourceException) {
            DownloadStatus.Failed(e.reason.message)
        } catch (e: StorageException) {
            DownloadStatus.Failed(if (e.isFull) R.string.error_storage_full else R.string.error_storage)
        }
    }

    private fun showProgress(id: Long, progress: DownloadProgress) = change(id) {
        // A cancelled download can report once more before it stops.
        if (it.status is DownloadStatus.Running) it.copy(status = DownloadStatus.Running(progress)) else it
    }

    private fun setStatus(id: Long, status: DownloadStatus) = change(id) { it.copy(status = status) }

    private fun change(id: Long, change: (DownloadItem) -> DownloadItem) =
        _items.update { items -> items.map { if (it.id == id) change(it) else it } }
}
