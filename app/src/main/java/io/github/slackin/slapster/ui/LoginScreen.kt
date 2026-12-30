package io.github.slackin.slapster.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.R
import io.github.slackin.slapster.Screen
import io.github.slackin.slapster.login.KeyFile
import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.message
import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceException.Reason
import io.github.slackin.slapster.source.ssh.HostKey
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    screen: Screen.LogIn,
    onLogIn: (Login, remember: Boolean) -> Unit,
    onTrust: (remember: Boolean) -> Unit,
    onDistrust: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var username by rememberSaveable(screen.username) { mutableStateOf(screen.username) }
    // Not saveable: Android would write it to disk unencrypted.
    var password by remember { mutableStateOf("") }
    var keyFile by remember { mutableStateOf<KeyFile?>(null) }
    var rememberLogin by rememberSaveable { mutableStateOf(true) }
    val enabled = !screen.isConnecting
    val canLogIn = enabled && username.isNotBlank()
    val logIn = {
        val key = keyFile?.key
        val login = if (key == null) {
            Login.Account(username.trim(), password)
        } else {
            Login.Key(username.trim(), key, passphrase = password)
        }
        if (canLogIn) onLogIn(login, rememberLogin)
    }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.log_in_to, screen.server.displayName),
            style = MaterialTheme.typography.titleLarge,
        )
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text(stringResource(R.string.username)) },
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        keyFile?.let {
            Text(stringResource(R.string.key_file, it.name), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(stringResource(if (keyFile == null) R.string.password else R.string.passphrase)) },
            enabled = enabled,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { logIn() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier.fillMaxWidth().toggleable(
                value = rememberLogin,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { rememberLogin = it },
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = rememberLogin, onCheckedChange = null, Modifier.padding(8.dp), enabled = enabled)
            Text(stringResource(R.string.remember_login))
        }
        if (screen.isConnecting) LinearProgressIndicator(Modifier.fillMaxWidth())
        screen.failure?.takeIf { screen.hostKey == null }?.let {
            Text(stringResource(it.message), color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = logIn, enabled = canLogIn, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.log_in))
        }
        if (screen.server.protocol == Protocol.SSH) {
            KeyFileButton(hasKey = keyFile != null, enabled, Modifier.fillMaxWidth()) {
                keyFile = it
                password = ""
            }
        } else {
            TextButton(
                onClick = { onLogIn(Login.Guest, rememberLogin) },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.connect_as_guest))
            }
        }
    }
    screen.hostKey?.let {
        HostKeyDialog(
            screen.server,
            it,
            isChanged = screen.failure == Reason.HOST_KEY_CHANGED,
            onTrust = { onTrust(rememberLogin) },
            onDistrust,
        )
    }
}

/** Switches between a key and a password. */
@Composable
private fun KeyFileButton(hasKey: Boolean, enabled: Boolean, modifier: Modifier, onChange: (KeyFile?) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<Int?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file != null) scope.launch {
            val key = KeyFile.read(resolver, file)
            problem = if (key == null) R.string.not_a_key else null
            if (key != null) onChange(key)
        }
    }
    val pick = {
        problem = try {
            picker.launch(arrayOf("*/*")) // Keys have no file type of their own.
            null
        } catch (_: ActivityNotFoundException) {
            R.string.cannot_pick_files
        }
    }
    problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    TextButton(onClick = { if (hasKey) onChange(null) else pick() }, enabled = enabled, modifier = modifier) {
        Text(stringResource(if (hasKey) R.string.use_password else R.string.use_key_file))
    }
}

@Composable
private fun HostKeyDialog(
    server: Server,
    key: HostKey,
    isChanged: Boolean,
    onTrust: () -> Unit,
    onDistrust: () -> Unit,
) = AlertDialog(
    onDismissRequest = onDistrust,
    title = { Text(stringResource(if (isChanged) R.string.host_key_changed_title else R.string.host_key_new_title)) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(
                    if (isChanged) R.string.host_key_changed else R.string.host_key_new,
                    server.displayName,
                ),
            )
            SelectionContainer {
                Text(
                    "${key.type}\n${key.fingerprint}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(stringResource(if (isChanged) R.string.host_key_changed_note else R.string.host_key_new_note))
        }
    },
    confirmButton = { TextButton(onTrust) { Text(stringResource(R.string.trust)) } },
    dismissButton = { TextButton(onDistrust) { Text(stringResource(R.string.cancel)) } },
)
