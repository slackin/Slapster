package io.github.slackin.slapster.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.R
import io.github.slackin.slapster.Screen
import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.message

@Composable
fun LoginScreen(
    screen: Screen.LogIn,
    onLogIn: (Login, remember: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var username by rememberSaveable(screen.username) { mutableStateOf(screen.username) }
    // Not saveable: Android would write it to disk unencrypted.
    var password by remember { mutableStateOf("") }
    var rememberLogin by rememberSaveable { mutableStateOf(true) }
    val enabled = !screen.isConnecting
    val canLogIn = enabled && username.isNotBlank()
    val logIn = { if (canLogIn) onLogIn(Login.Account(username.trim(), password), rememberLogin) }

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
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(stringResource(R.string.password)) },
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
        screen.failure?.let {
            Text(stringResource(it.message), color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = logIn, enabled = canLogIn, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.log_in))
        }
        TextButton(
            onClick = { onLogIn(Login.Guest, rememberLogin) },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.connect_as_guest))
        }
    }
}
