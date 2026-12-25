package io.github.slackin.slapster

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.slackin.slapster.discovery.NetworkScanner
import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.source.MusicSource
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.open
import io.github.slackin.slapster.transfer.DeviceCheck
import io.github.slackin.slapster.transfer.DeviceCopy
import io.github.slackin.slapster.transfer.DeviceLibrary
import io.github.slackin.slapster.transfer.DownloadRequest
import io.github.slackin.slapster.transfer.OnDevice
import io.github.slackin.slapster.transfer.PickedFolder
import io.github.slackin.slapster.transfer.StorageException
import io.github.slackin.slapster.transfer.safeFileName
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Servers : Screen

    data class LogIn(
        val server: Server,
        /** Opened after logging in. */
        val folders: List<Folder> = emptyList(),
        val username: String = "",
        val isConnecting: Boolean = false,
        val failure: SourceException.Reason? = null,
    ) : Screen

    data class Browser(
        val server: Server,
        /** Path from the server's top level, share first. Empty at the top level. */
        val folders: List<Folder>,
        /** Null while loading. */
        val entries: List<SourceEntry>? = null,
        val failure: SourceException.Reason? = null,
    ) : Screen
}

data class UiState(
    val screen: Screen = Screen.Servers,
    val servers: List<Server> = emptyList(),
    val isScanning: Boolean = false,
    val hasNetwork: Boolean = true,
    val defaultFolder: DefaultFolder? = null,
    val downloadFolder: Uri? = null,
    val isShowingDownloads: Boolean = false,
    val isAskingForDownloadFolder: Boolean = false,
    /** By entry ID. Entries that haven't been compared yet are missing. */
    val onDevice: Map<String, DeviceCopy> = emptyMap(),
    val downloadChoice: DownloadChoice? = null,
)

/** A download the user is about to start. */
data class DownloadChoice(
    val entry: SourceEntry,
    /** Path in the download folder. A folder's contents go straight into it. */
    val folder: List<String>,
    /** Set while choosing another folder. */
    val chooser: FolderChooser? = null,
)

data class FolderChooser(
    val path: List<String>,
    /** Names of the folders in it. Null while loading. */
    val folders: List<String>? = null,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as SlapsterApplication
    private val scanner = NetworkScanner()
    private val downloadQueue = app.downloads
    val downloads = downloadQueue.items

    private val _state = MutableStateFlow(
        UiState(defaultFolder = app.settings.defaultFolder, downloadFolder = app.settings.downloadFolder),
    )
    val state = _state.asStateFlow()

    private class Connection(val server: Server, val login: Login, val source: MusicSource) {
        /** Folders already listed, by ID. The top level is "". */
        private val listed = ConcurrentHashMap<String, List<SourceEntry>>()

        fun listed(folderId: String?): List<SourceEntry>? = listed[folderId.orEmpty()]

        suspend fun list(folderId: String?): List<SourceEntry> = listed(folderId)
            ?: withContext(Dispatchers.IO) { source.list(folderId) }.also { listed[folderId.orEmpty()] = it }

        fun forgetListed() = listed.clear()
    }

    private var connection: Connection? = null
    private var loading: Job? = null
    private var comparing: Job? = null

    /** The download folder's contents. Read again when they may have changed. */
    private var library: DeviceLibrary? = null

    /** Waiting for the user to choose a download folder. */
    private var pendingDownload: DownloadChoice? = null

    /** Read afresh each time the chooser opens, as downloads create folders. */
    private var chooserLibrary: DeviceLibrary? = null

    /** Where the user last chose to save something, so that the next album is quick to add. */
    private var lastChosenFolder = emptyList<String>()

    init {
        if (_state.value.defaultFolder != null) openDefault() else scan()
        viewModelScope.launch {
            downloads.map { items -> items.filterNot { it.status.isActive } }
                .distinctUntilChanged()
                .collect { deviceChanged() }
        }
    }

    // Servers and logging in

    fun scan() {
        if (_state.value.isScanning) return
        val own = app.network.use()
        _state.update { it.copy(servers = emptyList(), hasNetwork = own != null, isScanning = own != null) }
        if (own == null) return
        viewModelScope.launch {
            scanner.scan(own).collect { found ->
                _state.update { it.copy(servers = it.servers.with(found)) }
            }
            _state.update { it.copy(isScanning = false) }
        }
    }

    fun showServers() {
        loading?.cancel()
        show(Screen.Servers)
        if (_state.value.servers.isEmpty()) scan()
    }

    fun openDefault() {
        _state.value.defaultFolder?.let { openServer(it.server, it.folders) }
    }

    /** Uses the saved login if there is one, and asks for one otherwise. */
    fun openServer(server: Server, folders: List<Folder> = emptyList()) {
        loading?.cancel()
        show(Screen.Browser(server, folders))
        loading = viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { app.savedLogins.load(server.address) }
            if (saved == null) {
                show(Screen.LogIn(server, folders))
            } else {
                connectTo(server, saved)
                openFolders(folders)
            }
        }
    }

    fun logIn(login: Login, remember: Boolean) {
        val screen = _state.value.screen as? Screen.LogIn ?: return
        val username = (login as? Login.Account)?.username.orEmpty()
        show(screen.copy(username = username, isConnecting = true, failure = null))
        loading?.cancel()
        loading = viewModelScope.launch {
            val connection = connectTo(screen.server, login)
            try {
                connection.list(null)
            } catch (e: SourceException) {
                show(screen.copy(username = username, isConnecting = false, failure = e.reason))
                return@launch
            }
            withContext(Dispatchers.IO) {
                if (remember) {
                    app.savedLogins.save(screen.server.address, login)
                } else {
                    app.savedLogins.forget(screen.server.address)
                }
            }
            openFolders(screen.folders)
        }
    }

    fun logOut() {
        val server = connection?.server ?: return
        app.savedLogins.forget(server.address)
        if (_state.value.defaultFolder?.server?.address == server.address) saveDefault(null)
        disconnect()
        showServers()
    }

    // Browsing

    fun openFolder(entry: SourceEntry) {
        val screen = _state.value.screen as? Screen.Browser ?: return
        openFolders(screen.folders + Folder(entry.id, entry.name))
    }

    fun refresh() {
        val screen = _state.value.screen as? Screen.Browser ?: return
        connection?.forgetListed()
        library = null
        openFolders(screen.folders)
    }

    fun back() {
        val state = _state.value
        val screen = state.screen
        when {
            state.downloadChoice?.chooser != null -> chooserUp()
            state.isShowingDownloads -> showDownloads(false)
            screen is Screen.Browser && screen.folders.isNotEmpty() -> openFolders(screen.folders.dropLast(1))
            else -> showServers()
        }
    }

    /** Makes the current folder the default, or clears it if it already is. Returns whether it now is. */
    fun toggleDefault(): Boolean {
        val screen = _state.value.screen as? Screen.Browser ?: return false
        val connection = connection ?: return false
        val isDefault = _state.value.defaultFolder?.isAt(screen) != true
        saveDefault(if (isDefault) DefaultFolder(screen.server, screen.folders) else null)
        if (isDefault) {
            app.background.launch {
                app.savedLogins.save(connection.server.address, connection.login)
            }
        }
        return isDefault
    }

    private fun openFolders(folders: List<Folder>) {
        loading?.cancel()
        val connection = connection ?: return
        val id = folders.lastOrNull()?.id
        val screen = Screen.Browser(connection.server, folders, connection.listed(id))
        show(screen)
        if (screen.entries != null) {
            compareWithDevice()
            return
        }
        loading = viewModelScope.launch {
            try {
                show(screen.copy(entries = connection.list(id)))
                compareWithDevice()
            } catch (e: SourceException) {
                if (e.isAboutLogin) {
                    val username = (connection.login as? Login.Account)?.username.orEmpty()
                    show(Screen.LogIn(connection.server, folders, username, failure = e.reason))
                } else {
                    show(screen.copy(failure = e.reason))
                }
            }
        }
    }

    /** Files may have been added or deleted, by a download or another app. */
    fun deviceChanged() {
        library = null
        compareWithDevice()
    }

    /** Finds out which entries of the current folder are already on the device. */
    private fun compareWithDevice() {
        comparing?.cancel()
        val screen = _state.value.screen as? Screen.Browser ?: return
        val entries = screen.entries ?: return
        val connection = connection ?: return
        // Shares are left out: they are often far more than anyone would download.
        if (screen.folders.isEmpty()) return
        val library = openLibrary() ?: return
        val base = defaultFoldersOn(connection.server)

        comparing = viewModelScope.launch(Dispatchers.IO) {
            try {
                DeviceCheck(
                    library,
                    connection::list,
                    destinationOf = { downloadPath(it, screen.folders, base) },
                    onResult = ::mark,
                ).check(entries)
            } catch (_: SourceException) {
                // The server went away. Browsing will report it; marks can wait.
            } catch (_: StorageException) {
                // The SD card was taken out, so nothing on it counts.
                _state.update { it.copy(onDevice = emptyMap()) }
            }
        }
    }

    private fun openLibrary(): DeviceLibrary? = library
        ?: app.settings.downloadFolder
            ?.let { DeviceLibrary(PickedFolder.open(app.contentResolver, it)) }
            ?.also { library = it }

    private suspend fun mark(marks: Map<String, DeviceCopy>) {
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(onDevice = it.onDevice + marks) }
    }

    /** Needed when the same server folder now belongs somewhere else on the device. */
    private fun compareAgainFromScratch() {
        _state.update { it.copy(onDevice = emptyMap()) }
        compareWithDevice()
    }

    private fun defaultFoldersOn(server: Server): List<Folder>? =
        _state.value.defaultFolder?.takeIf { it.server.address == server.address }?.folders

    private fun connectTo(server: Server, login: Login): Connection {
        disconnect()
        val source = server.open(login, beforeConnect = { app.network.use() })
        return Connection(server, login, source).also { connection = it }
    }

    private fun disconnect() {
        val source = connection?.source ?: return
        connection = null
        comparing?.cancel()
        _state.update { it.copy(onDevice = emptyMap()) }
        app.background.launch { source.close() }
    }

    // Downloading

    fun download(entry: SourceEntry) {
        val screen = _state.value.screen as? Screen.Browser ?: return
        download(entry, screen.folders)
    }

    fun downloadCurrentFolder() {
        val screen = _state.value.screen as? Screen.Browser ?: return
        val folder = screen.folders.lastOrNull() ?: return
        download(SourceEntry(folder.id, folder.name, isFolder = true), screen.folders.dropLast(1))
    }

    private fun download(entry: SourceEntry, parents: List<Folder>) {
        val connection = connection ?: return
        val copy = _state.value.onDevice[entry.id]
        val choice = DownloadChoice(
            entry,
            // What's missing from an album belongs with the rest of it.
            folder = copy?.folder.takeIf { entry.isFolder && copy?.amount == OnDevice.SOME }
                ?: downloadPath(entry, parents, defaultFoldersOn(connection.server)),
        )
        if (app.settings.downloadFolder == null) {
            pendingDownload = choice
            _state.update { it.copy(isAskingForDownloadFolder = true) }
        } else {
            showChoice(choice)
        }
    }

    fun startDownload() {
        val choice = _state.value.downloadChoice ?: return
        showChoice(null)
        val connection = connection ?: return
        downloadQueue.add(DownloadRequest(connection.server, connection.login, choice.entry, choice.folder))
    }

    fun cancelChoice() = showChoice(null)

    // Choosing where a download goes

    /** Starts at the last chosen folder, or as much of its path as there still is. */
    fun openChooser() {
        val folder = app.settings.downloadFolder ?: return
        chooserLibrary = DeviceLibrary(PickedFolder.open(app.contentResolver, folder))
        showInChooser(lastChosenFolder, orParent = true)
    }

    fun openInChooser(name: String) {
        val chooser = _state.value.downloadChoice?.chooser ?: return
        showInChooser(chooser.path + name)
    }

    /** The folder itself is created when the download starts. */
    fun createInChooser(name: String) {
        val chooser = _state.value.downloadChoice?.chooser ?: return
        val safeName = safeFileName(name)
        // Uses the existing folder's own spelling, if there is one.
        openInChooser(chooser.folders?.firstOrNull { it.equals(safeName, ignoreCase = true) } ?: safeName)
    }

    fun useChooserFolder() {
        val choice = _state.value.downloadChoice ?: return
        val path = choice.chooser?.path ?: return
        lastChosenFolder = path
        showChoice(choice.copy(folder = choice.entry.folderIn(path), chooser = null))
    }

    private fun chooserUp() {
        val choice = _state.value.downloadChoice ?: return
        val path = choice.chooser?.path ?: return
        if (path.isEmpty()) showChoice(choice.copy(chooser = null)) else showInChooser(path.dropLast(1))
    }

    private fun showInChooser(path: List<String>, orParent: Boolean = false) {
        val choice = _state.value.downloadChoice ?: return
        val library = chooserLibrary ?: return
        val planned = downloads.value.filter { it.status.isActive }.map { it.request.destination }
        showChoice(choice.copy(chooser = FolderChooser(path)))
        viewModelScope.launch {
            val shown = withContext(Dispatchers.IO) {
                try {
                    val start = if (orParent) library.existingPart(path, planned) else path
                    FolderChooser(start, library.foldersIn(start, planned))
                } catch (_: StorageException) {
                    FolderChooser(path, emptyList()) // Downloading will report what's wrong.
                }
            }
            _state.update { state ->
                val current = state.downloadChoice
                if (current?.chooser?.path != path) return@update state
                state.copy(downloadChoice = current.copy(chooser = shown))
            }
        }
    }

    private fun showChoice(choice: DownloadChoice?) = _state.update { it.copy(downloadChoice = choice) }

    // Downloads and the download folder

    /** [uri] is null if the user backed out. */
    fun downloadFolderPicked(uri: Uri?) {
        if (uri != null) {
            app.settings.setDownloadFolder(uri)
            library = null
            lastChosenFolder = emptyList()
            showChoice(pendingDownload)
        }
        cancelDownloadFolder()
        _state.update { it.copy(downloadFolder = app.settings.downloadFolder) }
        compareAgainFromScratch()
    }

    fun cancelDownloadFolder() {
        pendingDownload = null
        _state.update { it.copy(isAskingForDownloadFolder = false) }
    }

    /** Hides the question while the folder picker is open. */
    fun downloadFolderPickerOpened() = _state.update { it.copy(isAskingForDownloadFolder = false) }

    fun showDownloads(show: Boolean) = _state.update { it.copy(isShowingDownloads = show) }

    fun cancelDownload(id: Long) = downloadQueue.cancel(id)

    fun retryDownload(id: Long) = downloadQueue.retry(id)

    fun clearFinishedDownloads() = downloadQueue.clearFinished()

    private fun show(screen: Screen) = _state.update { it.copy(screen = screen) }

    private fun saveDefault(folder: DefaultFolder?) {
        app.settings.defaultFolder = folder
        _state.update { it.copy(defaultFolder = folder) }
        compareAgainFromScratch()
    }

    override fun onCleared() = disconnect()
}

fun DefaultFolder.isAt(screen: Screen.Browser) =
    server.address == screen.server.address && folders == screen.folders

/**
 * Where [entry] goes inside the download folder: the folder for a file, or for a
 * folder's contents. The server's layout is kept, starting below the default
 * folder [base], or below the share for anything outside it.
 */
internal fun downloadPath(entry: SourceEntry, parents: List<Folder>, base: List<Folder>?): List<String> {
    val folders = if (entry.isFolder) parents + Folder(entry.id, entry.name) else parents
    val isInBase = base != null && folders.take(base.size) == base
    return folders.drop(if (isInBase) base.size else 1).map { safeFileName(it.name) }
}

/** Where this goes if the user chooses to put it in [path]. */
fun SourceEntry.folderIn(path: List<String>): List<String> = if (isFolder) path + safeFileName(name) else path

/** Adds [found], or replaces the entry for the same server, in a stable order. */
internal fun List<Server>.with(found: Server): List<Server> =
    (filterNot { it.protocol == found.protocol && it.address == found.address } + found)
        .sortedWith(
            compareBy(
                { it.protocol },
                { server -> server.address.split('.').fold(0L) { acc, part -> acc * 256 + part.toLong() } },
            ),
        )
