package io.github.slackin.slapster.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.R
import io.github.slackin.slapster.UiState
import io.github.slackin.slapster.source.Server

@Composable
fun ServersScreen(
    state: UiState,
    onScan: () -> Unit,
    onOpen: (Server) -> Unit,
    onOpenDefault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Header(stringResource(R.string.servers_title)) {
            if (state.isScanning) {
                Text(
                    stringResource(R.string.scanning),
                    Modifier.padding(end = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                ActionIcon(R.drawable.ic_refresh, R.string.scan_again, onScan)
            }
        }
        if (state.isScanning) LinearProgressIndicator(Modifier.fillMaxWidth())

        LazyColumn {
            state.defaultFolder?.let { default ->
                item(key = "default") {
                    ListItem(
                        headlineContent = { Text(default.folders.lastOrNull()?.name ?: default.server.displayName) },
                        supportingContent = { Text(stringResource(R.string.default_on, default.server.displayName)) },
                        leadingContent = { Icon(painterResource(R.drawable.ic_star), null) },
                        modifier = Modifier.clickable(onClick = onOpenDefault),
                    )
                }
            }
            items(state.servers, key = { "${it.protocol}/${it.address}" }) { server ->
                ListItem(
                    headlineContent = { Text(server.displayName) },
                    supportingContent = { Text("${server.protocol.label} · ${server.address}") },
                    modifier = Modifier.clickable { onOpen(server) },
                )
            }
            if (!state.hasNetwork) {
                item { Message(stringResource(R.string.no_network)) }
            } else if (state.servers.isEmpty() && !state.isScanning) {
                item { Message(stringResource(R.string.no_servers)) }
            }
        }
    }
}
