package io.github.slackin.slapster.ui

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.DownloadChoice
import io.github.slackin.slapster.FolderChooser
import io.github.slackin.slapster.R
import io.github.slackin.slapster.folderIn

@Composable
fun DownloadDialog(
    choice: DownloadChoice,
    downloadFolder: Uri,
    onDownload: () -> Unit,
    onChooseFolder: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                stringResource(R.string.download_item, choice.entry.name),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.save_to), style = MaterialTheme.typography.labelLarge)
                Text((downloadFolderPath(downloadFolder) + choice.folder).joinToString(" / "))
                if (choice.skipsCopies) {
                    Text(
                        stringResource(R.string.skips_copies),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onChooseFolder) { Text(stringResource(R.string.choose_other_folder)) }
            }
        },
        confirmButton = { TextButton(onDownload) { Text(stringResource(R.string.download)) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun FolderChooserScreen(
    choice: DownloadChoice,
    chooser: FolderChooser,
    downloadFolder: Uri,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onCreate: (String) -> Unit,
    onUse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isNaming by rememberSaveable { mutableStateOf(false) }
    val path = downloadFolderPath(downloadFolder) + chooser.path

    Column(modifier) {
        Header(path.last(), path.dropLast(1).joinToString(" / "), onBack) {
            TextButton({ isNaming = true }) { Text(stringResource(R.string.new_folder)) }
        }
        if (chooser.folders == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f)) {
            items(chooser.folders.orEmpty(), key = { it }) { name ->
                ListItem(
                    headlineContent = { Text(name) },
                    leadingContent = { Icon(painterResource(R.drawable.ic_folder), null) },
                    modifier = Modifier.clickable { onOpen(name) },
                )
            }
            if (chooser.folders?.isEmpty() == true) item { Message(stringResource(R.string.no_folders_here)) }
        }
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.will_be_saved_as, savedAs(choice, path, chooser)),
                Modifier.weight(1f).padding(end = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onUse) { Text(stringResource(R.string.save_here)) }
        }
    }

    if (isNaming) {
        NameDialog(
            title = R.string.new_folder,
            label = R.string.folder_name,
            onDone = {
                isNaming = false
                onCreate(it)
            },
            onCancel = { isNaming = false },
        )
    }
}

/** "Green Day / Dookie": the open folder and what will be in it. */
private fun savedAs(choice: DownloadChoice, path: List<String>, chooser: FolderChooser): String {
    val name = if (choice.entry.isFolder) choice.entry.folderIn(chooser.path).last() else choice.entry.name
    return "${path.last()} / $name"
}
