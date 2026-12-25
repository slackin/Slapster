package io.github.slackin.slapster.ui

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.R
import io.github.slackin.slapster.transfer.DEVICE_STORAGE
import io.github.slackin.slapster.transfer.DownloadItem
import io.github.slackin.slapster.transfer.DownloadStatus
import io.github.slackin.slapster.transfer.DownloadSummary
import io.github.slackin.slapster.transfer.INTERNAL_VOLUME
import io.github.slackin.slapster.transfer.fraction

@Composable
fun DownloadsScreen(
    items: List<DownloadItem>,
    downloadFolder: Uri?,
    onBack: () -> Unit,
    onChangeFolder: () -> Unit,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Header(stringResource(R.string.downloads), onBack = onBack) {
            if (items.any { !it.status.isActive }) {
                TextButton(onClear) { Text(stringResource(R.string.clear_finished)) }
            }
        }
        LazyColumn {
            item(key = "folder") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.save_to)) },
                    supportingContent = {
                        Text(
                            downloadFolder?.let { downloadFolderPath(it).joinToString(" / ") }
                                ?: stringResource(R.string.not_chosen),
                        )
                    },
                    trailingContent = {
                        TextButton(onChangeFolder) {
                            Text(stringResource(if (downloadFolder == null) R.string.choose else R.string.change))
                        }
                    },
                )
                HorizontalDivider()
            }
            if (items.isEmpty()) item { Message(stringResource(R.string.no_downloads)) }
            // Newest first.
            items(items.asReversed(), key = { it.id }) { Download(it, onCancel, onRetry) }
        }
    }
}

@Composable
private fun Download(item: DownloadItem, onCancel: (Long) -> Unit, onRetry: (Long) -> Unit) {
    val status = item.status
    ListItem(
        headlineContent = { Text(item.request.entry.name) },
        supportingContent = {
            Column {
                val progress = (status as? DownloadStatus.Running)?.progress
                if (progress != null) {
                    LinearProgressIndicator(
                        { progress.fraction },
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    )
                }
                if (item.request.destination.isNotEmpty()) Text(item.request.destination.joinToString(" / "))
                Text(
                    describe(status),
                    color = if (status is DownloadStatus.Failed) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        },
        trailingContent = {
            when {
                status.isActive -> TextButton({ onCancel(item.id) }) { Text(stringResource(R.string.cancel)) }
                status !is DownloadStatus.Done ->
                    TextButton({ onRetry(item.id) }) { Text(stringResource(R.string.try_again)) }
            }
        },
    )
}

@Composable
private fun describe(status: DownloadStatus): String = when (status) {
    DownloadStatus.Queued -> stringResource(R.string.waiting)
    is DownloadStatus.Running -> status.progress?.let {
        val context = LocalContext.current
        stringResource(
            R.string.progress,
            it.filesDone,
            it.filesTotal,
            Formatter.formatShortFileSize(context, it.bytesDone),
            Formatter.formatShortFileSize(context, it.bytesTotal),
        )
    } ?: stringResource(R.string.preparing)
    is DownloadStatus.Done -> describe(status.summary)
    is DownloadStatus.Failed -> stringResource(status.message)
    DownloadStatus.Cancelled -> stringResource(R.string.cancelled)
}

@Composable
private fun describe(summary: DownloadSummary): String {
    val parts = listOf(
        R.plurals.files_downloaded to summary.downloaded,
        R.plurals.files_already_there to summary.alreadyThere,
        R.plurals.files_kept to summary.keptExisting,
        R.plurals.files_unreadable to summary.unreadable,
    ).filter { it.second > 0 }
    if (parts.isEmpty()) return stringResource(R.string.nothing_to_download)
    return parts.map { (text, count) -> pluralStringResource(text, count, count) }.joinToString("\n")
}

@Composable
fun ChooseFolderDialog(onChoose: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.choose_folder_title)) },
        text = { Text(stringResource(R.string.choose_folder_text)) },
        confirmButton = { TextButton(onChoose) { Text(stringResource(R.string.choose)) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

/** "SD card", "Music" for a folder on the device, and just its name for one from another app. */
@Composable
internal fun downloadFolderPath(tree: Uri): List<String> {
    val id = DocumentsContract.getTreeDocumentId(tree)
    if (tree.authority != DEVICE_STORAGE) return listOf(id)
    val volume = stringResource(
        if (id.substringBefore(':') == INTERNAL_VOLUME) R.string.internal_storage else R.string.sd_card,
    )
    return listOf(volume) + id.substringAfter(':').split('/').filter { it.isNotEmpty() }
}

/** Where the folder picker starts: Music on the SD card, or on internal storage without one. */
fun suggestedDownloadFolder(context: Context): Uri = folderOnStorage(context, Environment.DIRECTORY_MUSIC)

/** A folder on the SD card, or on internal storage without one. */
fun folderOnStorage(context: Context, path: String): Uri {
    val sdCard = context.getSystemService(StorageManager::class.java).storageVolumes
        .firstOrNull { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }
        ?.uuid
    return DocumentsContract.buildDocumentUri(DEVICE_STORAGE, "${sdCard ?: INTERNAL_VOLUME}:$path")
}
