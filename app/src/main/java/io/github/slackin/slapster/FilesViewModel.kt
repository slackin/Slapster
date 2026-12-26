package io.github.slackin.slapster

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.slackin.slapster.files.FileCount
import io.github.slackin.slapster.files.FileJob
import io.github.slackin.slapster.files.FileJobState
import io.github.slackin.slapster.files.FilePath
import io.github.slackin.slapster.files.OnConflict
import io.github.slackin.slapster.files.count
import io.github.slackin.slapster.files.holds
import io.github.slackin.slapster.source.isMusicFile
import io.github.slackin.slapster.source.isVideoFile
import io.github.slackin.slapster.transfer.PickedFolder
import io.github.slackin.slapster.transfer.StorageException
import io.github.slackin.slapster.transfer.TargetEntry
import io.github.slackin.slapster.transfer.devicePath
import io.github.slackin.slapster.transfer.safeFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Files that were picked to be moved or copied to a folder that is still to be opened. */
data class PickedUp(val source: FilePath, val entries: List<TargetEntry>, val isMove: Boolean)

sealed interface FilesDialog {
    data object NewFolder : FilesDialog
    data class Rename(val name: String) : FilesDialog

    /** [count] is null until everything in the folders is counted. */
    data class Delete(val entries: List<TargetEntry>, val count: FileCount? = null) : FilesDialog

    /** Some names are [taken] in the folder that files should go to. */
    data class Conflict(val job: FileJob.Transfer, val taken: List<String>, val canCombine: Boolean) : FilesDialog
}

data class FilesState(
    val locations: List<Uri> = emptyList(),
    val downloadFolder: Uri? = null,
    /** Null while the list of locations is shown. */
    val path: FilePath? = null,
    /** Null while loading. */
    val entries: List<TargetEntry>? = null,
    val hasFailed: Boolean = false,
    /** The names of the selected files and folders. */
    val selected: Set<String> = emptySet(),
    val pickedUp: PickedUp? = null,
    val dialog: FilesDialog? = null,
    /** Shown once, briefly. */
    @param:StringRes val notice: Int? = null,
) {
    val selectedEntries: List<TargetEntry> get() = entries.orEmpty().filter { it.name in selected }
}

/** Browses and rearranges the files in the folders that the user picked. */
class FilesViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as SlapsterApplication

    private val _state = MutableStateFlow(FilesState())
    val state = _state.asStateFlow()
    val job = app.fileJobs.state

    /** The open folder is the last, and the ones that it is in come before it. */
    private var folders: List<PickedFolder> = emptyList()
    private var loading: Job? = null

    /** The folder that [PickedUp.source] leads to. */
    private var pickedUpFrom: PickedFolder? = null

    init {
        viewModelScope.launch { job.collect { if (it !is FileJobState.Running) refresh() } }
    }

    // Browsing

    fun refresh() {
        val locations = app.settings.locations
        _state.update { it.copy(locations = locations, downloadFolder = app.settings.downloadFolder) }
        val path = _state.value.path ?: return
        if (path.location in locations) show(path, folders.dropLast(1) + folders.last().reread()) else showLocations()
    }

    fun openLocation(location: Uri) =
        show(FilePath(location), listOf(PickedFolder.open(app.contentResolver, location)))

    fun openFolder(name: String) {
        val path = _state.value.path ?: return
        show(path + name, folders + (folders.last().existingFolder(name) ?: return))
    }

    /** Closes the selection, or goes up one folder. */
    fun back() {
        val state = _state.value
        val parent = state.path?.parent
        when {
            state.selected.isNotEmpty() -> select(emptySet())
            parent != null -> show(parent, folders.dropLast(1).let { it.dropLast(1) + it.last().reread() })
            else -> showLocations()
        }
    }

    private fun showLocations() {
        loading?.cancel()
        folders = emptyList()
        _state.update { it.copy(path = null, entries = null, hasFailed = false, selected = emptySet()) }
    }

    private fun show(path: FilePath, to: List<PickedFolder>) {
        loading?.cancel()
        folders = to
        val isSame = _state.value.path == path
        _state.update {
            if (isSame) it else it.copy(path = path, entries = null, hasFailed = false, selected = emptySet())
        }
        loading = viewModelScope.launch {
            val entries = withContext(Dispatchers.IO) {
                try {
                    to.last().entries().sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
                } catch (_: StorageException) {
                    null
                }
            }
            _state.update { state ->
                val names = entries.orEmpty().map { it.name }.toSet()
                state.copy(entries = entries, hasFailed = entries == null, selected = state.selected intersect names)
            }
        }
    }

    /** [uri] is null if the user backed out. */
    fun locationPicked(uri: Uri?) {
        if (uri == null) return
        app.settings.addLocation(uri)
        refresh()
    }

    /** [uri] is null if the user backed out. */
    fun saveFolderPicked(uri: Uri?) {
        if (uri == null) return
        app.settings.setDownloadFolder(uri)
        refresh()
    }

    /** Only takes it off the list. The folder itself stays as it is. */
    fun removeLocation(location: Uri) {
        app.settings.removeLocation(location)
        refresh()
    }

    /**
     * Plays a file with [play], which gets the paths of the music in the folder and
     * of the file, and says if it could. Otherwise returns how to open it in another app.
     */
    fun open(entry: TargetEntry, play: (songs: List<String>, startAt: String) -> Boolean): Intent? {
        val state = _state.value
        val path = state.path ?: return null
        val folder = devicePath(path.location)?.let { (listOf(it) + path.names).joinToString("/") }
        if (folder != null && (isMusicFile(entry.name) || isVideoFile(entry.name))) {
            val songs = state.entries.orEmpty().filter { !it.isFolder && isMusicFile(it.name) }.map { "$folder/${it.name}" }
            if (play(songs, "$folder/${entry.name}")) return null
        }
        val uri = folders.last().uriOf(entry.name) ?: return null
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, app.contentResolver.getType(uri) ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    // Selecting

    fun toggle(name: String) = _state.value.selected.let { select(if (name in it) it - name else it + name) }

    fun selectAll() = select(_state.value.entries.orEmpty().map { it.name }.toSet())

    private fun select(names: Set<String>) = _state.update { it.copy(selected = names) }

    // Changing

    fun ask(dialog: FilesDialog?) {
        _state.update { it.copy(dialog = dialog) }
        if (dialog !is FilesDialog.Delete || dialog.count != null) return
        val folder = folders.last()
        viewModelScope.launch {
            val count = withContext(Dispatchers.IO) {
                try {
                    folder.count(dialog.entries.map { it.name })
                } catch (_: StorageException) {
                    null // Deleting will report what's wrong.
                }
            }
            _state.update { if (it.dialog == dialog) it.copy(dialog = dialog.copy(count = count)) else it }
        }
    }

    fun createFolder(name: String) = change { folder ->
        val safeName = safeFileName(name)
        if (folder.find(safeName) == null) folder.folder(safeName) else notify(R.string.name_taken)
    }

    fun rename(name: String, newName: String) = change { folder ->
        val safeName = safeFileName(newName)
        val isFree = safeName.equals(name, ignoreCase = true) || folder.find(safeName) == null
        if (isFree) folder.rename(name, safeName) else notify(R.string.name_taken)
    }

    /** For changes that are done at once, and need no [FileJob]. */
    private fun change(action: (PickedFolder) -> Unit) {
        ask(null)
        select(emptySet())
        val folder = folders.last().reread()
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    action(folder)
                } catch (_: StorageException) {
                    notify(R.string.error_files)
                }
            }
            refresh()
        }
    }

    fun delete(entries: List<TargetEntry>) {
        ask(null)
        val path = _state.value.path ?: return
        if (start(FileJob.Delete(path, entries.map { it.name }))) select(emptySet())
    }

    /** The files stay where they are until [putDown]. */
    fun pickUp(entries: List<TargetEntry>, isMove: Boolean) {
        pickedUpFrom = folders.last()
        _state.update { it.copy(pickedUp = PickedUp(checkNotNull(it.path), entries, isMove), selected = emptySet()) }
    }

    fun cancelPickUp() {
        pickedUpFrom = null
        _state.update { it.copy(pickedUp = null) }
    }

    /** Moves or copies what was picked up to the open folder, or first asks what to do about names that are taken. */
    fun putDown() {
        val pickedUp = _state.value.pickedUp ?: return
        val path = _state.value.path ?: return
        val source = pickedUpFrom ?: return
        val target = folders.last().reread()
        val job = FileJob.Transfer(pickedUp.source, pickedUp.entries.map { it.name }, path, pickedUp.isMove, OnConflict.SKIP)
        viewModelScope.launch {
            val taken = withContext(Dispatchers.IO) {
                try {
                    if (job.names.any { source.holds(it, target) }) return@withContext null
                    pickedUp.entries.filter { target.find(safeFileName(it.name)) != null }
                } catch (_: StorageException) {
                    emptyList() // The job will report what's wrong.
                }
            }
            when {
                taken == null -> notify(R.string.into_itself)
                source.id == target.id && job.isMove -> notify(R.string.already_here)
                source.id == target.id -> transfer(job.copy(onConflict = OnConflict.KEEP_BOTH))
                taken.isEmpty() -> transfer(job)
                else -> {
                    val canCombine = taken.any { it.isFolder && target.existingFolder(it.name) != null }
                    ask(FilesDialog.Conflict(job, taken.map { it.name }, canCombine))
                }
            }
        }
    }

    fun transfer(job: FileJob.Transfer) {
        ask(null)
        if (start(job)) cancelPickUp()
    }

    private fun start(job: FileJob): Boolean {
        val hasStarted = app.fileJobs.start(job)
        if (!hasStarted) notify(R.string.files_busy)
        return hasStarted
    }

    fun cancelJob() = app.fileJobs.cancel()

    fun dismissJob() = app.fileJobs.dismiss()

    fun notify(@StringRes message: Int) = _state.update { it.copy(notice = message) }

    fun noticeShown() = _state.update { it.copy(notice = null) }
}
