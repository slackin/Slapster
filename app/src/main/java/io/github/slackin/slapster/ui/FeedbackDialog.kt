package io.github.slackin.slapster.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import io.github.slackin.slapster.FeedbackState
import io.github.slackin.slapster.FeedbackViewModel
import io.github.slackin.slapster.R

/** As many as the server takes. */
private const val MAX_LETTERS = 4000
private const val MIN_HEIGHT_FOR_TITLE_DP = 480

@Composable
fun FeedbackDialog(state: FeedbackState, model: FeedbackViewModel) = AlertDialog(
    onDismissRequest = model::close,
    // Keeps the buttons above the keyboard, also on small screens.
    modifier = Modifier.safeDrawingPadding(),
    properties = DialogProperties(decorFitsSystemWindows = false),
    // In landscape, the keyboard would leave no room to see what is typed.
    title = if (LocalConfiguration.current.screenHeightDp < MIN_HEIGHT_FOR_TITLE_DP) {
        null
    } else {
        { Text(stringResource(R.string.send_feedback)) }
    },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            OutlinedTextField(
                value = state.message,
                onValueChange = { model.write(it.take(MAX_LETTERS)) },
                label = { Text(stringResource(R.string.feedback_message)) },
                enabled = !state.isSending,
                minLines = 3,
                maxLines = 6,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.email,
                onValueChange = model::writeEmail,
                label = { Text(stringResource(R.string.feedback_email)) },
                enabled = !state.isSending,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth(),
            )
            SmallText(stringResource(R.string.feedback_details, state.details.toString()))
            state.screenshot?.let { screenshot ->
                Row(
                    Modifier.fillMaxWidth().toggleable(
                        state.includesScreenshot,
                        enabled = !state.isSending,
                        role = Role.Checkbox,
                        onValueChange = model::includeScreenshot,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(state.includesScreenshot, onCheckedChange = null, enabled = !state.isSending)
                    Text(stringResource(R.string.feedback_screenshot))
                }
                if (state.includesScreenshot) {
                    Image(
                        screenshot.asImageBitmap(),
                        stringResource(R.string.feedback_screenshot_description),
                        Modifier.fillMaxWidth().heightIn(max = 120.dp),
                    )
                }
            }
            if (state.opensWhenShaken == true) SmallText(stringResource(R.string.feedback_shaking))
        }
    },
    confirmButton = {
        TextButton(model::send, enabled = !state.isSending && state.message.isNotBlank()) {
            Text(stringResource(if (state.isSending) R.string.feedback_sending else R.string.feedback_send))
        }
    },
    dismissButton = {
        TextButton(model::close, enabled = !state.isSending) { Text(stringResource(R.string.cancel)) }
    },
)

@Composable
private fun SmallText(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
