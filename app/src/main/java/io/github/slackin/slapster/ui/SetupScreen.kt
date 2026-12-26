package io.github.slackin.slapster.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.R

/**
 * Asks for the user's folders when the app is first opened. Without them, it can't
 * tell what's already on the device when browsing a server.
 */
@Composable
fun SetupScreen(
    saveFolder: Uri?,
    otherFolders: List<Uri>,
    onChooseSaveFolder: () -> Unit,
    onAddFolder: () -> Unit,
    onRemoveFolder: (Uri) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Header(stringResource(R.string.setup_title))
        LazyColumn(Modifier.weight(1f)) {
            item(key = "text") { Message(stringResource(R.string.setup_text)) }
            item(key = "save") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.save_folder)) },
                    supportingContent = {
                        Text(
                            saveFolder?.let { downloadFolderPath(it).joinToString(" / ") }
                                ?: stringResource(R.string.setup_save_folder),
                        )
                    },
                    leadingContent = { StepIcon(isDone = saveFolder != null) },
                    trailingContent = {
                        if (saveFolder == null) {
                            Button(onChooseSaveFolder) { Text(stringResource(R.string.choose)) }
                        } else {
                            TextButton(onChooseSaveFolder) { Text(stringResource(R.string.change)) }
                        }
                    },
                )
            }
            item(key = "others") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.other_folders)) },
                    supportingContent = { Text(stringResource(R.string.setup_other_folders)) },
                    leadingContent = { StepIcon(isDone = otherFolders.isNotEmpty()) },
                    trailingContent = { TextButton(onAddFolder) { Text(stringResource(R.string.add)) } },
                )
            }
            items(otherFolders, key = { it.toString() }) { folder ->
                ListItem(
                    headlineContent = { Text(downloadFolderPath(folder).joinToString(" / ")) },
                    trailingContent = { TextButton({ onRemoveFolder(folder) }) { Text(stringResource(R.string.remove)) } },
                    modifier = Modifier.padding(start = 40.dp), // Lines up with the text above.
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            if (saveFolder == null) {
                TextButton(onDone) { Text(stringResource(R.string.skip_setup)) }
            } else {
                Button(onDone) { Text(stringResource(R.string.done)) }
            }
        }
    }
}

@Composable
private fun StepIcon(isDone: Boolean) = Icon(
    painterResource(if (isDone) R.drawable.ic_check else R.drawable.ic_folder),
    contentDescription = null,
    tint = if (isDone) onDeviceColor else MaterialTheme.colorScheme.onSurfaceVariant,
)
