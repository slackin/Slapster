package io.github.slackin.slapster.transfer

import android.content.Context
import androidx.annotation.StringRes
import io.github.slackin.slapster.R
import io.github.slackin.slapster.Settings
import io.github.slackin.slapster.discovery.LocalNetwork
import io.github.slackin.slapster.login.HostKeys
import io.github.slackin.slapster.login.ServerLogins
import io.github.slackin.slapster.message
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.open
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

data class DownloadRequest(
    val server: Server,
    val entry: SourceEntry,
    /** Folder path inside the download folder. See [Downloader.download]. */
    val destination: List<String>,
    /** Whether to leave out what is already somewhere else on the device. */
    val skipsCopies: Boolean = false,
    /** If set, only these files are downloaded, and [entry] only says what they are. */
    val files: List<FileToDownload>? = null,
)

data class FileToDownload(val entry: SourceEntry, val destination: List<String>)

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
 * Downloads one request at a time while [DownloadService] is running. Unfinished
 * requests are kept in [store], and continue when the app is next opened. Files
 * that were already downloaded are skipped then. Use from the main thread.
 */
class DownloadQueue(
    private val context: Context,
    private val settings: Settings,
    private val network: LocalNetwork,
    private val logins: ServerLogins,
    private val hostKeys: HostKeys,
    private val store: DownloadStore,
    private val background: CoroutineScope,
) {
    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items = _items.asStateFlow()

    private var nextId = 0L
    private var isRestored = false
    private var running: Pair<Long, Deferred<DownloadStatus>>? = null

    /** Continues what was left when the app was closed. */
    fun resume() {
        background.launch {
            if (store.load().any { it.status.isActive }) {
                withContext(Dispatchers.Main) { DownloadService.start(context) }
            } else {
                withContext(Dispatchers.Main) { restore() }
            }
        }
    }

    private suspend fun restore() {
        if (isRestored) return
        val saved = withContext(Dispatchers.IO) { store.load() }
        if (isRestored) return
        isRestored = true
        _items.update { added ->
            // Numbered again, because new ones may have been added meanwhile.
            saved.map { it.copy(id = nextId++) } + added
        }
        background.launch {
            // Progress isn't saved, so it shouldn't cause writing either.
            _items.distinctUntilChangedBy { items -> items.map { Triple(it.id, it.status.isActive, it.status::class) } }
                .collect(store::save)
        }
    }

    fun add(request: DownloadRequest) {
        val isWaiting = _items.value.any {
            it.status.isActive && it.request.server == request.server &&
                it.request.entry.id == request.entry.id && it.request.files == request.files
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
        restore()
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
        val login = logins.find(request.server) ?: return DownloadStatus.Failed(R.string.error_login_needed)
        return try {
            val index = if (request.skipsCopies) DeviceLibrary.open(context.contentResolver, settings)?.index() else null
            request.server.open(login, hostKeys, beforeConnect = { network.useFor(request.server) }).use { source ->
                val downloader = Downloader(source, PickedFolder.open(context.contentResolver, folder)) {
                    showProgress(item.id, it)
                }
                DownloadStatus.Done(
                    if (request.files == null) {
                        downloader.download(request.entry, request.destination, index)
                    } else {
                        downloader.download(request.files)
                    },
                )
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
