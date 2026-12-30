package io.github.slackin.slapster.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.R
import io.github.slackin.slapster.UiState
import io.github.slackin.slapster.VpnSearch
import io.github.slackin.slapster.source.Server

@Composable
fun ServersScreen(
    state: UiState,
    onScan: () -> Unit,
    onOpen: (Server) -> Unit,
    onOpenDefault: () -> Unit,
    onSearchVpn: (Boolean) -> Unit,
    /** Returns false if the VPN doesn't lead there. */
    onAddNetwork: (address: String) -> Boolean,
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
                item { Message(stringResource(if (state.isCutOff) R.string.cut_off else R.string.no_servers)) }
            }
            state.vpn?.let { vpn -> item(key = "vpn") { VpnItem(vpn, onSearchVpn, onAddNetwork) } }
        }
    }
}

private const val NETWORKS_SHOWN = 3

/** Only there while a VPN is on. */
@Composable
private fun VpnItem(vpn: VpnSearch, onSearch: (Boolean) -> Unit, onAddNetwork: (String) -> Boolean) {
    var isAdding by rememberSaveable { mutableStateOf(false) }
    Column {
        HorizontalDivider()
        ListItem(
            headlineContent = { Text(stringResource(R.string.search_vpn)) },
            supportingContent = {
                Text(
                    when {
                        !vpn.isOn -> stringResource(R.string.search_vpn_note)
                        vpn.networks.isEmpty() -> stringResource(R.string.search_vpn_unknown)
                        else -> vpn.networks.take(NETWORKS_SHOWN).joinToString(", ") +
                            if (vpn.networks.size > NETWORKS_SHOWN) " …" else ""
                    },
                )
            },
            trailingContent = { Switch(vpn.isOn, onCheckedChange = null) },
            modifier = Modifier.toggleable(vpn.isOn, role = Role.Switch, onValueChange = onSearch),
        )
        if (vpn.isOn) {
            ListItem(
                headlineContent = { Text(stringResource(R.string.add_network)) },
                leadingContent = { Icon(painterResource(R.drawable.ic_add), null) },
                modifier = Modifier.clickable { isAdding = true },
            )
        }
    }
    if (isAdding) {
        AddNetworkDialog(
            onAdd = { address -> onAddNetwork(address).also { if (it) isAdding = false } },
            onCancel = { isAdding = false },
        )
    }
}

@Composable
private fun AddNetworkDialog(onAdd: (String) -> Boolean, onCancel: () -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    var isWrong by rememberSaveable { mutableStateOf(false) }
    val add = { isWrong = !onAdd(address.trim()) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.add_network)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.add_network_note))
                OutlinedTextField(
                    value = address,
                    onValueChange = {
                        address = it
                        isWrong = false
                    },
                    label = { Text(stringResource(R.string.network_address)) },
                    isError = isWrong,
                    supportingText = if (isWrong) ({ Text(stringResource(R.string.network_address_wrong)) }) else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                )
            }
        },
        confirmButton = { TextButton(add, enabled = address.isNotBlank()) { Text(stringResource(R.string.add)) } },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
