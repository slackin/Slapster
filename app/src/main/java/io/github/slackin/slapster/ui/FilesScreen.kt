package io.github.slackin.slapster.ui

import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.FilesDialog
import io.github.slackin.slapster.FilesState
import io.github.slackin.slapster.FilesViewModel
import io.github.slackin.slapster.PickedUp
import io.github.slackin.slapster.R
import io.github.slackin.slapster.files.FileJobState
import io.github.slackin.slapster.files.FilePath
import io.github.slackin.slapster.files.OnConflict
import io.github.slackin.slapster.source.isMusicFile
import io.github.slackin.slapster.source.isVideoFile
import io.github.slackin.slapster.title
import io.github.slackin.slapster.transfer.TargetEntry

@Composable
fun FilesScreen(
    state: FilesState,
    job: FileJobState?,
    model: FilesViewModel,
    /** Remembers how far each folder was scrolled. */
    folderStates: SaveableStateHolder,
    onOpen: (TargetEntry) -> Unit,
    onAddLocation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        val content = Modifier.weight(1f)
        if (state.path == null) {
            Locations(state, model, onAddLocation, content)
        } else {
            Folder(state, state.path, model, folderStates, onOpen, content)
        }
        JobBar(job, onCancel = model::cancelJob, onDismiss = model::dismissJob)
        state.pickedUp?.let { PickedUpBar(it, canPutDown = state.path != null, model) }
    }
    state.dialog?.let { Dialogs(it, model) }
}

@Composable
private fun Locations(state: FilesState, model: FilesViewModel, onAdd: () -> Unit, modifier: Modifier) {
    Column(modifier) {
        Header(stringResource(R.string.files))
        LazyColumn {
            items(state.locations, key = { it.toString() }) { location ->
                Location(location, isDownloadFolder = location == state.downloadFolder, model)
            }
            item(key = "add") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.add_location)) },
                    supportingContent = { Text(stringResource(R.string.add_location_text)) },
                    leadingContent = {
                        Icon(painterResource(R.drawable.ic_add), null, tint = MaterialTheme.colorScheme.primary)
                    },
                    modifier = Modifier.clickable(onClick = onAdd),
                )
            }
        }
    }
}

@Composable
private fun Location(location: Uri, isDownloadFolder: Boolean, model: FilesViewModel) {
    val path = downloadFolderPath(location)
    val details = listOfNotNull(
        path.dropLast(1).joinToString(" / ").ifEmpty { null },
        if (isDownloadFolder) stringResource(R.string.save_folder) else null,
    )
    ListItem(
        headlineContent = { Text(path.last()) },
        supportingContent = if (details.isEmpty()) null else ({ Text(details.joinToString(" · ")) }),
        leadingContent = { Icon(painterResource(R.drawable.ic_folder), null) },
        trailingContent = if (isDownloadFolder) {
            null
        } else {
            { Menu(R.string.remove_location to { model.removeLocation(location) }) }
        },
        modifier = Modifier.clickable { model.openLocation(location) },
    )
}

@Composable
private fun Folder(
    state: FilesState,
    path: FilePath,
    model: FilesViewModel,
    folderStates: SaveableStateHolder,
    onOpen: (TargetEntry) -> Unit,
    modifier: Modifier,
) {
    val entries = state.entries
    Column(modifier) {
        if (state.selected.isEmpty()) {
            val names = downloadFolderPath(path.location) + path.names
            Header(names.last(), names.dropLast(1).joinToString(" / "), onBack = model::back) {
                ActionIcon(R.drawable.ic_new_folder, R.string.new_folder) { model.ask(FilesDialog.NewFolder) }
                Menu(R.string.select_all to model::selectAll, R.string.refresh to model::refresh)
            }
        } else {
            val selected = state.selectedEntries
            Header(selected.size.toString(), stringResource(R.string.selected), onBack = model::back) {
                ActionIcon(R.drawable.ic_copy, R.string.copy) { model.pickUp(selected, isMove = false) }
                ActionIcon(R.drawable.ic_move, R.string.move) { model.pickUp(selected, isMove = true) }
                ActionIcon(R.drawable.ic_delete, R.string.delete) { model.ask(FilesDialog.Delete(selected)) }
                Menu(R.string.select_all to model::selectAll)
            }
        }
        when {
            state.hasFailed -> {
                Message(stringResource(R.string.error_folder))
                TextButton(model::refresh, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(R.string.try_again)) }
            }
            entries == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            entries.isEmpty() -> Message(stringResource(R.string.empty_folder))
            else -> folderStates.SaveableStateProvider("files ${path.location} ${path.names}") {
                LazyColumn {
                    items(entries, key = { it.name }) { entry ->
                        val isSelected = if (state.selected.isEmpty()) null else entry.name in state.selected
                        Entry(entry, isSelected, model) {
                            if (entry.isFolder) model.openFolder(entry.name) else onOpen(entry)
                        }
                    }
                }
            }
        }
    }
}

/** [isSelected] is null while nothing is being selected. */
@Composable
private fun Entry(entry: TargetEntry, isSelected: Boolean?, model: FilesViewModel, onOpen: () -> Unit) {
    val icon = when {
        isSelected == true -> R.drawable.ic_check
        entry.isFolder -> R.drawable.ic_folder
        isMusicFile(entry.name) -> R.drawable.ic_music
        isVideoFile(entry.name) -> R.drawable.ic_video
        else -> R.drawable.ic_file
    }
    val size = Formatter.formatShortFileSize(LocalContext.current, entry.sizeBytes)
    ListItem(
        headlineContent = { Text(entry.name) },
        supportingContent = if (entry.isFolder) null else ({ Text(size) }),
        leadingContent = { Icon(painterResource(icon), null) },
        trailingContent = {
            if (isSelected != null) {
                Spacer(Modifier.size(48.dp)) // As big as the button, so that nothing jumps.
            } else {
                Menu(
                    R.string.select to { model.toggle(entry.name) },
                    R.string.rename to { model.ask(FilesDialog.Rename(entry.name)) },
                    R.string.copy to { model.pickUp(listOf(entry), isMove = false) },
                    R.string.move to { model.pickUp(listOf(entry), isMove = true) },
                    R.string.delete to { model.ask(FilesDialog.Delete(listOf(entry))) },
                )
            }
        },
        colors = if (isSelected == true) {
            ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        } else {
            ListItemDefaults.colors()
        },
        modifier = Modifier
            .combinedClickable(
                onClick = { if (isSelected == null) onOpen() else model.toggle(entry.name) },
                onLongClickLabel = stringResource(R.string.select),
                onLongClick = { model.toggle(entry.name) },
            )
            .semantics { if (isSelected != null) selected = isSelected },
    )
}

/** What is being moved or copied, until the user has opened the folder that it should go to. */
@Composable
private fun PickedUpBar(pickedUp: PickedUp, canPutDown: Boolean, model: FilesViewModel) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                OneLine(describe(pickedUp.entries))
                if (!canPutDown) {
                    Text(
                        stringResource(R.string.open_target),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(model::cancelPickUp) { Text(stringResource(R.string.cancel)) }
            if (canPutDown) {
                Button(model::putDown) {
                    Text(stringResource(if (pickedUp.isMove) R.string.move_here else R.string.copy_here))
                }
            }
        }
    }
}

@Composable
private fun describe(entries: List<TargetEntry>): String =
    entries.singleOrNull()?.name ?: pluralStringResource(R.plurals.item_count, entries.size, entries.size)

/** Shows what is being done, and afterwards only what the user wouldn't notice otherwise. */
@Composable
private fun JobBar(state: FileJobState?, onCancel: () -> Unit, onDismiss: () -> Unit) {
    val text = when (state) {
        is FileJobState.Running -> {
            val progress = state.progress
            val title = stringResource(state.job.title)
            val files = stringResource(R.string.files_of, progress.filesDone, progress.filesTotal)
            if (progress.filesTotal == 0) title else "$title · $files"
        }
        is FileJobState.Failed -> stringResource(if (state.isFull) R.string.error_files_full else R.string.error_files)
        is FileJobState.Finished -> {
            val skipped = state.summary.skipped
            if (skipped == 0) return
            pluralStringResource(R.plurals.items_skipped, skipped, skipped)
        }
        is FileJobState.Cancelled, null -> return
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth()) {
            val progress = (state as? FileJobState.Running)?.progress
            when {
                progress == null -> Unit
                progress.filesTotal == 0 -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> LinearProgressIndicator({ progress.fraction }, Modifier.fillMaxWidth())
            }
            Row(
                Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text,
                    Modifier.weight(1f),
                    color = if (state is FileJobState.Failed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
                if (progress != null) {
                    TextButton(onCancel) { Text(stringResource(R.string.cancel)) }
                } else {
                    TextButton(onDismiss) { Text(stringResource(R.string.ok)) }
                }
            }
        }
    }
}

@Composable
private fun Dialogs(dialog: FilesDialog, model: FilesViewModel) {
    val onCancel = { model.ask(null) }
    when (dialog) {
        FilesDialog.NewFolder ->
            NameDialog(R.string.new_folder, R.string.folder_name, onDone = model::createFolder, onCancel = onCancel)
        is FilesDialog.Rename -> NameDialog(
            R.string.rename,
            R.string.new_name,
            onDone = { model.rename(dialog.name, it) },
            onCancel = onCancel,
            initial = dialog.name,
            done = R.string.rename,
        )
        is FilesDialog.Delete -> AlertDialog(
            onDismissRequest = onCancel,
            title = {
                Text(
                    stringResource(
                        if (dialog.entries.size == 1) R.string.delete_question else R.string.delete_several,
                        describe(dialog.entries),
                    ),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                val count = dialog.count
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (count == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        val size = Formatter.formatShortFileSize(LocalContext.current, count.bytes)
                        Text(pluralStringResource(R.plurals.files_and_size, count.files, count.files, size))
                    }
                    Text(stringResource(R.string.delete_warning))
                }
            },
            confirmButton = {
                TextButton({ model.delete(dialog.entries) }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
        )
        is FilesDialog.Conflict -> AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(stringResource(R.string.conflict_title)) },
            text = {
                Column {
                    val taken = dialog.taken
                    Text(
                        taken.singleOrNull()?.let { stringResource(R.string.conflict_one, it) }
                            ?: pluralStringResource(R.plurals.conflict_several, taken.size, taken.size),
                        Modifier.padding(bottom = 8.dp),
                    )
                    val choose = { choice: OnConflict -> model.transfer(dialog.job.copy(onConflict = choice)) }
                    if (dialog.canCombine) {
                        TextButton({ choose(OnConflict.COMBINE) }) { Text(stringResource(R.string.combine_folders)) }
                    }
                    TextButton({ choose(OnConflict.KEEP_BOTH) }) { Text(stringResource(R.string.keep_both)) }
                    // With nothing else to do, skipping is the same as cancelling.
                    if (dialog.job.names.size > taken.size) {
                        TextButton({ choose(OnConflict.SKIP) }) { Text(stringResource(R.string.skip_taken)) }
                    }
                }
            },
            confirmButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
