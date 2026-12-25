package io.github.slackin.slapster.ui

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.R
import io.github.slackin.slapster.Screen
import io.github.slackin.slapster.message
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.isMusic
import io.github.slackin.slapster.transfer.DeviceCopy
import io.github.slackin.slapster.transfer.DownloadItem
import io.github.slackin.slapster.transfer.DownloadStatus
import io.github.slackin.slapster.transfer.OnDevice
import io.github.slackin.slapster.transfer.safeFileName

private val onDeviceColor = Color(0xFF81C784)

class BrowserActions(
    val onBack: () -> Unit,
    val onOpen: (SourceEntry) -> Unit,
    val onDownload: (SourceEntry) -> Unit,
    val onDownloadAll: () -> Unit,
    val onToggleDefault: () -> Unit,
    val onRefresh: () -> Unit,
    val onShowDownloads: () -> Unit,
    val onShowServers: () -> Unit,
    val onLogOut: () -> Unit,
)

@Composable
fun BrowserScreen(
    screen: Screen.Browser,
    isDefault: Boolean,
    onDevice: Map<String, DeviceCopy>,
    downloads: List<DownloadItem>,
    /** Remembers how far each folder was scrolled. Kept by the caller to outlive this screen. */
    folderStates: SaveableStateHolder,
    actions: BrowserActions,
    modifier: Modifier = Modifier,
) {
    val statuses = downloads
        .filter { it.request.server.address == screen.server.address }
        .associate { it.request.entry.id to it.status }

    Column(modifier) {
        val path = listOf(screen.server.displayName) + screen.folders.map { it.name }
        Header(path.last(), path.dropLast(1).joinToString(" / "), onBack = actions.onBack) {
            ActionIcon(
                if (isDefault) R.drawable.ic_star else R.drawable.ic_star_outline,
                if (isDefault) R.string.clear_default else R.string.set_default,
                actions.onToggleDefault,
            )
            Menu(canDownload = screen.folders.isNotEmpty(), actions)
        }
        val entries = screen.entries
        when {
            screen.failure != null -> {
                Message(stringResource(screen.failure.message))
                Row(Modifier.padding(horizontal = 4.dp)) {
                    TextButton(actions.onRefresh) { Text(stringResource(R.string.try_again)) }
                    TextButton(actions.onShowServers) { Text(stringResource(R.string.other_servers)) }
                }
            }
            entries == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            entries.isEmpty() -> Message(
                stringResource(if (screen.folders.isEmpty()) R.string.no_shares else R.string.empty_folder),
            )
            else -> folderStates.SaveableStateProvider(screen.folders.lastOrNull()?.id.orEmpty()) {
                LazyColumn {
                    items(entries, key = { it.id }) { entry -> Entry(entry, onDevice[entry.id], statuses[entry.id], actions) }
                }
            }
        }
    }
}

@Composable
private fun Entry(entry: SourceEntry, copy: DeviceCopy?, status: DownloadStatus?, actions: BrowserActions) {
    val icon = when {
        entry.isFolder -> R.drawable.ic_folder
        entry.isMusic -> R.drawable.ic_music
        else -> R.drawable.ic_file
    }
    val size = entry.sizeBytes?.let { Formatter.formatShortFileSize(LocalContext.current, it) }
    val details = listOfNotNull(size, copy?.let { describe(entry, it) }).joinToString(" · ")
    ListItem(
        headlineContent = { Text(entry.name) },
        supportingContent = if (details.isEmpty()) null else ({ Text(details) }),
        leadingContent = { Icon(painterResource(icon), null) },
        trailingContent = { DownloadState(entry, copy?.amount, status, actions) },
        modifier = if (entry.isFolder) Modifier.clickable { actions.onOpen(entry) } else Modifier,
    )
}

/** Says what the check mark or arrow doesn't: that it's incomplete, or in another place. */
@Composable
private fun describe(entry: SourceEntry, copy: DeviceCopy): String? {
    // A folder's name would only repeat what's above it, unless it was renamed.
    val place = copy.folder?.let {
        if (entry.isFolder && it.lastOrNull().equals(safeFileName(entry.name), ignoreCase = true)) it.dropLast(1) else it
    }
    val where = when {
        !copy.isElsewhere -> null
        place == null -> stringResource(R.string.in_several_folders)
        place.isEmpty() -> stringResource(R.string.in_save_folder)
        else -> stringResource(R.string.in_folder, place.joinToString(" / "))
    }
    return when (copy.amount) {
        OnDevice.NONE -> null
        OnDevice.SOME -> listOfNotNull(stringResource(R.string.partly_on_device), where).joinToString(", ")
        OnDevice.ALL -> where?.let { if (entry.isFolder) stringResource(R.string.on_this_device) + ", " + it else it }
    }
}

@Composable
private fun DownloadState(
    entry: SourceEntry,
    amount: OnDevice?,
    status: DownloadStatus?,
    actions: BrowserActions,
) {
    when {
        status?.isActive == true ->
            IconButton(actions.onShowDownloads) { CircularProgressIndicator(Modifier.size(24.dp)) }
        // As wide as the buttons, so they line up.
        amount == OnDevice.ALL -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_check),
                stringResource(R.string.on_device, entry.name),
                tint = onDeviceColor,
            )
        }
        else -> IconButton({ actions.onDownload(entry) }) {
            Icon(
                painterResource(R.drawable.ic_download),
                stringResource(R.string.download_item, entry.name),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun Menu(canDownload: Boolean, actions: BrowserActions) {
    var isOpen by remember { mutableStateOf(false) }
    Box(contentAlignment = Alignment.TopEnd) {
        ActionIcon(R.drawable.ic_more, R.string.more) { isOpen = true }
        DropdownMenu(isOpen, onDismissRequest = { isOpen = false }) {
            val choices = listOfNotNull(
                (R.string.download_folder to actions.onDownloadAll).takeIf { canDownload },
                R.string.refresh to actions.onRefresh,
                R.string.downloads to actions.onShowDownloads,
                R.string.other_servers to actions.onShowServers,
                R.string.log_out to actions.onLogOut,
            )
            for ((label, action) in choices) {
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    onClick = {
                        isOpen = false
                        action()
                    },
                )
            }
        }
    }
}
