package io.github.slackin.slapster.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.slackin.slapster.FeedbackViewModel
import io.github.slackin.slapster.MusicPage
import io.github.slackin.slapster.R
import io.github.slackin.slapster.SOURCE_CODE
import io.github.slackin.slapster.SlapsterApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val WEBSITE = "https://halcyon.tel/slapster/"
private const val LICENSES = "licenses"

@Composable
fun AboutPage(onOpen: (MusicPage) -> Unit, onBack: () -> Unit, feedback: FeedbackViewModel = viewModel()) {
    val feedbackState by feedback.state.collectAsStateWithLifecycle()
    val about = stringResource(R.string.about)
    val context = LocalContext.current
    val version = (context.applicationContext as SlapsterApplication).version
    // They're numbered to put them in order.
    val licenses = remember { context.assets.list(LICENSES).orEmpty().sorted() }
    val links = LocalUriHandler.current

    Header(about, onBack = onBack)
    LazyColumn {
        item {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
                Text(stringResource(R.string.version, version), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.free_software), Modifier.padding(top = 12.dp))
            }
        }
        item {
            Row(stringResource(R.string.send_feedback), stringResource(R.string.send_feedback_summary)) { feedback.open(about) }
        }
        feedbackState.opensWhenShaken?.let { isOn ->
            item {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.shake_for_feedback)) },
                    trailingContent = { Switch(isOn, onCheckedChange = null) },
                    modifier = Modifier.toggleable(isOn, role = Role.Switch, onValueChange = feedback::openWhenShaken),
                )
            }
        }
        item { Row(stringResource(R.string.car), stringResource(R.string.car_summary)) { links.openUri(WEBSITE + "support/#car") } }
        item { Row(stringResource(R.string.website), stringResource(R.string.website_summary)) { links.openUri(WEBSITE) } }
        item {
            Row(stringResource(R.string.privacy), stringResource(R.string.privacy_summary)) {
                links.openUri(WEBSITE + "privacy/")
            }
        }
        item { Row(stringResource(R.string.source_code), SOURCE_CODE) { links.openUri(SOURCE_CODE) } }
        item {
            HorizontalDivider()
            Text(
                stringResource(R.string.licenses),
                Modifier.padding(16.dp),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        items(licenses) { file -> Row(titleOf(file)) { onOpen(MusicPage.LicensePage(file)) } }
    }
}

@Composable
private fun Row(title: String, details: String? = null, onClick: () -> Unit) = ListItem(
    headlineContent = { Text(title) },
    supportingContent = details?.let { { Text(it) } },
    modifier = Modifier.clickable(onClick = onClick),
)

@Composable
fun LicensePage(file: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val paragraphs by produceState(emptyList<String>(), file) {
        value = withContext(Dispatchers.IO) {
            context.assets.open("$LICENSES/$file").bufferedReader().use { it.readText() }.split("\n\n")
        }
    }
    Header(titleOf(file), onBack = onBack)
    LazyColumn {
        items(paragraphs) {
            Text(
                it.trimEnd(),
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.SansSerif,
            )
        }
    }
}

private fun titleOf(file: String) = file.substringAfter(' ').removeSuffix(".txt")
