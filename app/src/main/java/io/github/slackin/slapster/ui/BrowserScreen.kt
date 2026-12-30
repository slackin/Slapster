package io.github.slackin.slapster.ui

import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.slackin.slapster.R
import io.github.slackin.slapster.Screen
import io.github.slackin.slapster.message
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.isMusic
import io.github.slackin.slapster.source.isVideo
import io.github.slackin.slapster.transfer.DeviceCopy
import io.github.slackin.slapster.transfer.DownloadItem
import io.github.slackin.slapster.transfer.DownloadStatus
import io.github.slackin.slapster.transfer.OnDevice
import io.github.slackin.slapster.transfer.safeFileName

internal val onDeviceColor = Color(0xFF81C784)
private val partlyOnDeviceColor = Color(0xFFFFB74D)

class BrowserActions(
    val onBack: () -> Unit,
    val onOpen: (SourceEntry) -> Unit,
    val onPlay: (SourceEntry) -> Unit,
    val onPlayAll: () -> Unit,
    val onDownload: (SourceEntry) -> Unit,
    val onDownloadAll: () -> Unit,
    val onFindNew: () -> Unit,
    val onToggleDefault: () -> Unit,
    val onRefresh: () -> Unit,
    val onShowDownloads: () -> Unit,
    val onChooseFolder: () -> Unit,
    val onShowServers: () -> Unit,
    val onLogOut: () -> Unit,
)

@Composable
fun BrowserScreen(
    screen: Screen.Browser,
    isDefault: Boolean,
    hasSaveFolder: Boolean,
    onDevice: Map<String, DeviceCopy>,
    downloads: List<DownloadItem>,
    /** Remembers how far each folder was scrolled. Kept by the caller to outlive this screen. */
    folderStates: SaveableStateHolder,
    actions: BrowserActions,
    modifier: Modifier = Modifier,
) {
    val statuses = downloads
        .filter { it.request.server.isSameAs(screen.server) }
        .associate { it.request.entry.id to it.status }

    Column(modifier) {
        val path = listOf(screen.server.displayName) + screen.folders.map { it.name }
        // SSH servers have a folder called "/".
        Header(path.last(), path.dropLast(1).filter { it != "/" }.joinToString(" / "), onBack = actions.onBack) {
            ActionIcon(R.drawable.ic_refresh, R.string.refresh, actions.onRefresh)
            ActionIcon(
                if (isDefault) R.drawable.ic_star else R.drawable.ic_star_outline,
                if (isDefault) R.string.clear_default else R.string.set_default,
                actions.onToggleDefault,
            )
            Menu(
                *listOfNotNull(
                    (R.string.play_folder to actions.onPlayAll).takeIf { screen.folders.isNotEmpty() },
                    (R.string.get_new to actions.onFindNew).takeIf { screen.folders.isNotEmpty() },
                    (R.string.download_folder to actions.onDownloadAll).takeIf { screen.folders.isNotEmpty() },
                    R.string.downloads to actions.onShowDownloads,
                    R.string.other_servers to actions.onShowServers,
                    (R.string.log_out to actions.onLogOut).takeIf { screen.server.protocol.needsLogin },
                ).toTypedArray(),
            )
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
                    if (!hasSaveFolder) {
                        item(key = "choose") {
                            Suggestion(
                                R.drawable.ic_folder,
                                R.string.choose_save_folder,
                                actions.onChooseFolder,
                                R.string.choose_save_folder_text,
                            )
                        }
                    }
                    if (isDefault && screen.folders.isNotEmpty()) {
                        item(key = "new") { Suggestion(R.drawable.ic_new, R.string.get_new, actions.onFindNew) }
                    }
                    items(entries, key = { it.id }) { entry -> Entry(entry, onDevice[entry.id], statuses[entry.id], actions) }
                }
            }
        }
    }
}

/** Something to do, above the files. */
@Composable
private fun Suggestion(
    @DrawableRes icon: Int,
    @StringRes title: Int,
    onClick: () -> Unit,
    @StringRes details: Int? = null,
) = ListItem(
    headlineContent = { Text(stringResource(title)) },
    supportingContent = details?.let { { Text(stringResource(it)) } },
    leadingContent = { Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.primary) },
    modifier = Modifier.clickable(onClick = onClick),
)

@Composable
private fun Entry(entry: SourceEntry, copy: DeviceCopy?, status: DownloadStatus?, actions: BrowserActions) {
    val icon = when {
        entry.isFolder -> R.drawable.ic_folder
        entry.isMusic -> R.drawable.ic_music
        entry.isVideo -> R.drawable.ic_video
        else -> R.drawable.ic_file
    }
    val size = entry.sizeBytes?.let { Formatter.formatShortFileSize(LocalContext.current, it) }
    val details = listOfNotNull(size, copy?.let { describe(entry, it) }).joinToString(" · ")
    val detailsColor = if (copy?.amount == OnDevice.SOME) partlyOnDeviceColor else Color.Unspecified
    ListItem(
        headlineContent = { Text(entry.name) },
        supportingContent = if (details.isEmpty()) null else ({ Text(details, color = detailsColor) }),
        leadingContent = { Icon(painterResource(icon), null) },
        trailingContent = { DownloadState(entry, copy?.amount, status, actions) },
        modifier = when {
            entry.isFolder -> Modifier.clickable { actions.onOpen(entry) }
            entry.isMusic || entry.isVideo -> Modifier.clickable { actions.onPlay(entry) }
            else -> Modifier
        },
    )
}

/** Says what the check mark or arrow doesn't: that it's incomplete, or in another place. */
@Composable
private fun describe(entry: SourceEntry, copy: DeviceCopy): String? {
    val place = copy.folder?.let { folder ->
        val path = folder.location?.let { downloadFolderPath(it.toUri()) }.orEmpty() + folder.path
        // A folder's name would only repeat what's above it, unless it was renamed.
        val isSameName = entry.isFolder && path.lastOrNull().equals(safeFileName(entry.name), ignoreCase = true)
        if (isSameName) path.dropLast(1) else path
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
        // Round like the check mark, with the arrow of the button below, to stand out from both.
        amount == OnDevice.SOME -> IconButton({ actions.onDownload(entry) }) {
            Icon(
                painterResource(R.drawable.ic_download_rest),
                stringResource(R.string.download_rest, entry.name),
                tint = partlyOnDeviceColor,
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
