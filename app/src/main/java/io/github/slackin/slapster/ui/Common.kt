package io.github.slackin.slapster.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.R
import io.github.slackin.slapster.transfer.DownloadItem
import io.github.slackin.slapster.transfer.DownloadStatus
import io.github.slackin.slapster.transfer.fraction

@Composable
internal fun Header(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) ActionIcon(R.drawable.ic_back, R.string.back, onBack)
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    // The end of a path says more than its start.
                    overflow = TextOverflow.StartEllipsis,
                )
            }
        }
        actions()
    }
}

@Composable
internal fun ActionIcon(@DrawableRes icon: Int, @StringRes label: Int, onClick: () -> Unit) {
    IconButton(onClick) { Icon(painterResource(icon), stringResource(label)) }
}

/** A "more" button that opens a menu. Each choice is a label and what it does. */
@Composable
internal fun Menu(vararg choices: Pair<Int, () -> Unit>) {
    var isOpen by remember { mutableStateOf(false) }
    Box(contentAlignment = Alignment.TopEnd) {
        ActionIcon(R.drawable.ic_more, R.string.more) { isOpen = true }
        DropdownMenu(isOpen, onDismissRequest = { isOpen = false }) {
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

@Composable
internal fun Message(text: String) {
    Text(text, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Sums up the downloads at the bottom of the screen. Shows nothing if there are none. */
@Composable
internal fun DownloadsBar(items: List<DownloadItem>, onClick: () -> Unit) {
    if (items.isEmpty()) return
    val running = items.firstOrNull { it.status is DownloadStatus.Running }
    val waiting = items.count { it.status == DownloadStatus.Queued }
    val failed = items.count { it.status is DownloadStatus.Failed }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
            val progress = (running?.status as? DownloadStatus.Running)?.progress
            when {
                progress != null -> LinearProgressIndicator({ progress.fraction }, Modifier.fillMaxWidth())
                running != null || waiting > 0 -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Text(
                when {
                    running != null && waiting > 0 ->
                        stringResource(R.string.downloading_and_waiting, running.request.entry.name, waiting)
                    running != null -> stringResource(R.string.downloading, running.request.entry.name)
                    waiting > 0 -> stringResource(R.string.preparing)
                    failed > 0 -> stringResource(R.string.some_downloads_failed)
                    else -> stringResource(R.string.downloads_finished)
                },
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
    }
}
