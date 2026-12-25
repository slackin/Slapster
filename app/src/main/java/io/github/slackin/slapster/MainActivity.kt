package io.github.slackin.slapster

import android.Manifest
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.slackin.slapster.ui.BrowserActions
import io.github.slackin.slapster.ui.BrowserScreen
import io.github.slackin.slapster.ui.ChooseFolderDialog
import io.github.slackin.slapster.ui.DownloadDialog
import io.github.slackin.slapster.ui.DownloadsBar
import io.github.slackin.slapster.ui.DownloadsScreen
import io.github.slackin.slapster.ui.FolderChooserScreen
import io.github.slackin.slapster.ui.LoginScreen
import io.github.slackin.slapster.ui.ServersScreen
import io.github.slackin.slapster.ui.suggestedDownloadFolder

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the system bars need light icons.
        val barStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

@Composable
private fun App(model: AppViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val downloads by model.downloads.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val folderStates = rememberSaveableStateHolder()
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
        model::downloadFolderPicked,
    )
    val pickFolder = {
        model.downloadFolderPickerOpened()
        folderPicker.launch(suggestedDownloadFolder(context))
    }

    // Files may have been added or deleted while another app was open.
    LifecycleEventEffect(Lifecycle.Event.ON_START) { model.deviceChanged() }
    BackHandler(enabled = state.isShowingDownloads || state.screen != Screen.Servers, onBack = model::back)
    if (downloads.isNotEmpty()) AskForNotifications()
    val choice = state.downloadChoice
    val downloadFolder = state.downloadFolder
    if (choice != null && choice.chooser == null && downloadFolder != null) {
        DownloadDialog(
            choice,
            downloadFolder,
            onDownload = model::startDownload,
            onChooseFolder = model::openChooser,
            onCancel = model::cancelChoice,
        )
    }
    if (state.isAskingForDownloadFolder) {
        ChooseFolderDialog(onChoose = pickFolder, onCancel = model::cancelDownloadFolder)
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        val chooser = choice?.chooser
        if (chooser != null && downloadFolder != null) {
            FolderChooserScreen(
                choice,
                chooser,
                downloadFolder,
                onBack = model::back,
                onOpen = model::openInChooser,
                onCreate = model::createInChooser,
                onUse = model::useChooserFolder,
                modifier = Modifier.weight(1f),
            )
            return@Column
        }
        if (state.isShowingDownloads) {
            DownloadsScreen(
                downloads,
                state.downloadFolder,
                onBack = model::back,
                onChangeFolder = pickFolder,
                onCancel = model::cancelDownload,
                onRetry = model::retryDownload,
                onClear = model::clearFinishedDownloads,
                modifier = Modifier.weight(1f),
            )
            return@Column
        }
        val content = Modifier.weight(1f)
        when (val screen = state.screen) {
            Screen.Servers -> ServersScreen(
                state,
                onScan = model::scan,
                onOpen = { model.openServer(it) },
                onOpenDefault = model::openDefault,
                modifier = content,
            )
            is Screen.LogIn -> LoginScreen(screen, model::logIn, content)
            is Screen.Browser -> BrowserScreen(
                screen,
                isDefault = state.defaultFolder?.isAt(screen) == true,
                state.onDevice,
                downloads,
                folderStates,
                BrowserActions(
                    onBack = model::back,
                    onOpen = model::openFolder,
                    onDownload = model::download,
                    onDownloadAll = model::downloadCurrentFolder,
                    onToggleDefault = {
                        val message = if (model.toggleDefault()) R.string.default_set else R.string.default_cleared
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    },
                    onRefresh = model::refresh,
                    onShowDownloads = { model.showDownloads(true) },
                    onShowServers = model::showServers,
                    onLogOut = model::logOut,
                ),
                content,
            )
        }
        DownloadsBar(downloads, onClick = { model.showDownloads(true) })
    }
}

/** Downloads work without it, but Android 13 and later won't show their progress. */
@Composable
private fun AskForNotifications() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { request.launch(Manifest.permission.POST_NOTIFICATIONS) }
}
