package io.github.slackin.slapster.ui

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.PlaylistDialog
import io.github.slackin.slapster.R
import io.github.slackin.slapster.WhatsNew
import io.github.slackin.slapster.message
import io.github.slackin.slapster.player.Playlist

/** Asks for a name. */
@Composable
internal fun NameDialog(
    @StringRes title: Int,
    @StringRes label: Int,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
    initial: String = "",
    @StringRes done: Int = R.string.create,
) {
    var name by rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    val finish = { if (name.isNotBlank()) onDone(name.trim()) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { finish() }),
                modifier = Modifier.focusRequester(focus),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = { TextButton(finish, enabled = name.isNotBlank()) { Text(stringResource(done)) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun PlaylistDialogs(
    dialog: PlaylistDialog,
    playlists: List<Playlist>,
    onAnswer: (name: String, playlist: Playlist?) -> Unit,
    onNewPlaylist: (PlaylistDialog.Create) -> Unit,
    onChooseFolder: () -> Unit,
    onCancel: () -> Unit,
) {
    when (dialog) {
        is PlaylistDialog.ChooseFolder -> ChooseFolderDialog(onChooseFolder, onCancel)
        is PlaylistDialog.Create -> NameDialog(
            R.string.new_playlist,
            R.string.playlist_name,
            onDone = { onAnswer(it, null) },
            onCancel = onCancel,
        )
        is PlaylistDialog.Rename -> NameDialog(
            R.string.rename,
            R.string.playlist_name,
            onDone = { onAnswer(it, null) },
            onCancel = onCancel,
            initial = dialog.playlist.name,
            done = R.string.rename,
        )
        is PlaylistDialog.Delete -> AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(stringResource(R.string.delete_playlist)) },
            text = { Text(stringResource(R.string.delete_playlist_text, dialog.playlist.name)) },
            confirmButton = { TextButton({ onAnswer("", null) }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
        )
        is PlaylistDialog.AddTo -> AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(stringResource(R.string.add_to_playlist)) },
            text = {
                LazyColumn {
                    items(playlists.filter { it.isOwn }, key = { it.id }) { playlist ->
                        ListItem(
                            headlineContent = { Text(playlist.name) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { onAnswer("", playlist) },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton({ onNewPlaylist(PlaylistDialog.Create(dialog.songs)) }) {
                    Text(stringResource(R.string.new_playlist))
                }
            },
            dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private const val NAMES_SHOWN = 6

@Composable
fun WhatsNewDialog(
    answer: WhatsNew,
    onDownload: (title: String) -> Unit,
    onSkip: () -> Unit,
    onClose: () -> Unit,
) {
    val found = answer as? WhatsNew.Found
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.whats_new)) },
        text = {
            when (answer) {
                is WhatsNew.Looking -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(pluralStringResource(R.plurals.folders_checked, answer.foldersRead, answer.foldersRead))
                }
                is WhatsNew.FirstTime -> Text(pluralStringResource(R.plurals.new_first_time, answer.files, answer.files))
                WhatsNew.Nothing -> Text(stringResource(R.string.nothing_new))
                WhatsNew.TooBig -> Text(stringResource(R.string.new_too_big))
                is WhatsNew.Failed -> Text(stringResource(answer.reason.message))
                is WhatsNew.Found -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val size = Formatter.formatShortFileSize(LocalContext.current, answer.sizeBytes)
                    Text(pluralStringResource(R.plurals.new_files, answer.files.size, answer.files.size, size))
                    answer.names.take(NAMES_SHOWN).forEach { OneLine("• $it") }
                    val more = answer.names.size - NAMES_SHOWN
                    if (more > 0) Text(pluralStringResource(R.plurals.and_more, more, more))
                }
            }
        },
        confirmButton = {
            if (found != null) {
                val title = stringResource(R.string.new_in, found.folder.name)
                TextButton({ onDownload(title) }) { Text(stringResource(R.string.download)) }
            } else {
                TextButton(onClose) {
                    Text(stringResource(if (answer is WhatsNew.Looking) R.string.cancel else R.string.ok))
                }
            }
        },
        dismissButton = {
            if (found != null) {
                Row {
                    TextButton(onSkip) { Text(stringResource(R.string.skip_new)) }
                    TextButton(onClose) { Text(stringResource(R.string.not_now)) }
                }
            }
        },
    )
}
