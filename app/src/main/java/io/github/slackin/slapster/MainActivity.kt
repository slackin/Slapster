package io.github.slackin.slapster

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.slackin.slapster.art.artOf
import io.github.slackin.slapster.feedback.ShakeDetector
import io.github.slackin.slapster.feedback.screenshot
import io.github.slackin.slapster.player.MediaIndex
import io.github.slackin.slapster.player.MediaKind
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.ui.BrowserActions
import io.github.slackin.slapster.ui.BrowserScreen
import io.github.slackin.slapster.ui.ChooseFolderDialog
import io.github.slackin.slapster.ui.DownloadDialog
import io.github.slackin.slapster.ui.DownloadsBar
import io.github.slackin.slapster.ui.DownloadsScreen
import io.github.slackin.slapster.ui.FeedbackDialog
import io.github.slackin.slapster.ui.FilesScreen
import io.github.slackin.slapster.ui.FolderChooserScreen
import io.github.slackin.slapster.ui.LoginScreen
import io.github.slackin.slapster.ui.MiniPlayer
import io.github.slackin.slapster.ui.MusicScreen
import io.github.slackin.slapster.ui.NowPlayingScreen
import io.github.slackin.slapster.ui.PlaylistDialogs
import io.github.slackin.slapster.ui.ServersScreen
import io.github.slackin.slapster.ui.SetupScreen
import io.github.slackin.slapster.ui.VideoPlayerScreen
import io.github.slackin.slapster.ui.VideosScreen
import io.github.slackin.slapster.ui.WhatsNewDialog
import io.github.slackin.slapster.ui.folderOnStorage
import io.github.slackin.slapster.ui.suggestedDownloadFolder
import kotlinx.coroutines.launch

private enum class AppTab(@param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    MUSIC(R.string.music, R.drawable.ic_music),
    VIDEOS(R.string.videos, R.drawable.ic_video),
    FILES(R.string.files, R.drawable.ic_folder),
    SERVERS(R.string.servers, R.drawable.ic_server),
}

class MainActivity : ComponentActivity() {
    private val player: PlayerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the system bars need light icons.
        val barStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        // Android remembers a film's orientation even if the app was closed during it.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (savedInstanceState == null) {
            showPlayerIfAsked(intent)
            (application as SlapsterApplication).downloads.resume()
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    var screen by remember { mutableStateOf("") }
                    App(player, onScreen = { screen = it })
                    FeedbackWhenShaken(screen)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showPlayerIfAsked(intent)
    }

    private fun showPlayerIfAsked(intent: Intent) {
        if (intent.getBooleanExtra(SHOW_PLAYER, false)) player.showFullScreen(true)
    }

    companion object {
        /** Set when the user taps the playback notification. */
        const val SHOW_PLAYER = "show-player"
    }
}

/** [onScreen] gets the name of what is shown, to go with feedback. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun App(player: PlayerViewModel, onScreen: (String) -> Unit) {
    val state by player.state.collectAsStateWithLifecycle()
    val library by player.library.collectAsStateWithLifecycle()
    val settings = (LocalContext.current.applicationContext as SlapsterApplication).settings
    var isSettingUp by rememberSaveable { mutableStateOf(settings.needsSetup) }
    if (isSettingUp) {
        val name = stringResource(R.string.setup_title)
        SideEffect { onScreen(name) }
        Setup(Modifier.fillMaxSize().safeDrawingPadding()) {
            settings.setupDone()
            isSettingUp = false
        }
        return
    }
    var tab by rememberSaveable {
        mutableStateOf(AppTab.entries.firstOrNull { it.name == settings.lastTab } ?: AppTab.MUSIC)
    }
    val screenStates = rememberSaveableStateHolder()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { player.checkAccess() }

    val context = LocalContext.current
    LaunchedEffect(library.notice) {
        library.notice?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        player.noticeShown()
    }
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
        player::saveFolderPicked,
    )
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        player.consentGiven(it.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(library.consentRequest) {
        library.consentRequest?.let { consent.launch(IntentSenderRequest.Builder(it).build()) }
        player.consentRequestShown()
    }
    library.dialog?.let { dialog ->
        PlaylistDialogs(
            dialog,
            library.playlists,
            onAnswer = player::answer,
            onNewPlaylist = player::ask,
            onChooseFolder = { folderPicker.launch(suggestedDownloadFolder(context)) },
            onCancel = { player.ask(null) },
        )
    }

    val video = state.video
    val screen = stringResource(if (video == null && state.isFullScreen) R.string.now_playing else tab.label)
    SideEffect { onScreen(screen) }
    if (video != null) {
        VideoPlayerScreen(video, state, player)
        return
    }
    val art = remember(library.music, state.songId) {
        library.music?.let { music -> state.songId?.let(music::song)?.let(music::artOf) }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        val content = Modifier.weight(1f)
        if (state.isFullScreen) {
            NowPlayingScreen(state, art, player, content)
            return@Column
        }
        when (tab) {
            AppTab.MUSIC -> {
                BackHandler(enabled = library.pages.size > 1, onBack = player::closePage)
                if (library.canReadMusic) {
                    MusicScreen(library, state.songId, player, screenStates, content)
                } else {
                    AskForAccess(MediaKind.MUSIC, player::checkAccess, content)
                }
            }
            AppTab.VIDEOS -> if (library.canReadVideos) {
                VideosScreen(library.videos, player, content)
            } else {
                AskForAccess(MediaKind.VIDEO, player::checkAccess, content)
            }
            AppTab.FILES -> FilesTab(screenStates, player::playFiles, content)
            AppTab.SERVERS -> Box(content) { ServersTab(screenStates, player::playFromServer) }
        }
        // There's no room for these above the keyboard on a small screen.
        if (!WindowInsets.isImeVisible) {
            MiniPlayer(state, art, player)
            TabBar(tab) {
                // Tapping Music again goes back to the start of it.
                if (it == tab && it == AppTab.MUSIC) player.goHome()
                tab = it
                settings.lastTab = it.name
            }
        }
    }
}

/** Shaking the device opens a dialog to write to Slapster's makers. The About page opens it too. */
@Composable
private fun FeedbackWhenShaken(screen: String, model: FeedbackViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val window = LocalActivity.current?.window
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentScreen by rememberUpdatedState(screen)
    if (state.opensWhenShaken == true) {
        // Only while the app is in front, as the sensor takes power.
        LifecycleResumeEffect(Unit) {
            val sensors = context.getSystemService(SensorManager::class.java)
            val detector = ShakeDetector {
                // The picture comes first, so that the dialog isn't in it.
                scope.launch { model.open(currentScreen, window?.screenshot()) }
            }
            sensors.registerListener(
                detector,
                sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER),
                SensorManager.SENSOR_DELAY_UI,
            )
            onPauseOrDispose { sensors.unregisterListener(detector) }
        }
    }
    LaunchedEffect(state.wasSent) {
        if (state.wasSent) Toast.makeText(context, R.string.feedback_sent, Toast.LENGTH_LONG).show()
        model.thanked()
    }
    if (state.isOpen) FeedbackDialog(state, model)
}

@Composable
private fun TabBar(selected: AppTab, onSelect: (AppTab) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.selectableGroup()) {
            for (tab in AppTab.entries) {
                val color = if (tab == selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Column(
                    Modifier.weight(1f)
                        .selectable(tab == selected, role = Role.Tab) { onSelect(tab) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(painterResource(tab.icon), null, tint = color)
                    Text(stringResource(tab.label), style = MaterialTheme.typography.labelMedium, color = color)
                }
            }
        }
    }
}

/** Explains why the app needs to read music or videos, and asks. */
@Composable
private fun AskForAccess(kind: MediaKind, onAnswer: () -> Unit, modifier: Modifier = Modifier) {
    val activity = LocalActivity.current
    val permission = MediaIndex.permissionFor(kind)
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isAllowed ->
        // After two refusals Android stops asking, and only its settings can change it.
        if (!isAllowed && activity?.shouldShowRequestPermissionRationale(permission) == false) {
            val app = Uri.fromParts("package", activity.packageName, null)
            activity.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
        }
        onAnswer()
    }
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(if (kind == MediaKind.MUSIC) R.string.allow_music else R.string.allow_videos))
        Button({ request.launch(permission) }) { Text(stringResource(R.string.allow_access)) }
    }
}

/** Choosing folders when the app is first opened. */
@Composable
private fun Setup(modifier: Modifier = Modifier, model: FilesViewModel = viewModel(), onDone: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val saveFolderPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::saveFolderPicked)
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::locationPicked)
    SetupScreen(
        state.downloadFolder,
        state.locations - setOfNotNull(state.downloadFolder),
        onChooseSaveFolder = { saveFolderPicker.launch(suggestedDownloadFolder(context)) },
        onAddFolder = { folderPicker.launch(folderOnStorage(context, "")) },
        onRemoveFolder = model::removeLocation,
        onDone,
        modifier,
    )
}

/** Browsing and rearranging the files on the device. */
@Composable
private fun FilesTab(
    folderStates: SaveableStateHolder,
    onPlay: (songs: List<String>, startAt: String) -> Boolean,
    modifier: Modifier = Modifier,
    model: FilesViewModel = viewModel(),
) {
    val state by model.state.collectAsStateWithLifecycle()
    val job by model.job.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::locationPicked)

    // Files may have changed while another tab or app was open.
    LifecycleEventEffect(Lifecycle.Event.ON_START) { model.refresh() }
    LaunchedEffect(state.notice) {
        state.notice?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        model.noticeShown()
    }
    BackHandler(enabled = state.path != null, onBack = model::back)
    FilesScreen(
        state,
        job,
        model,
        folderStates,
        onOpen = { entry ->
            model.open(entry, onPlay)?.let {
                try {
                    context.startActivity(it)
                } catch (_: ActivityNotFoundException) {
                    model.notify(R.string.no_app_for_file)
                }
            }
        },
        onAddLocation = { folderPicker.launch(folderOnStorage(context, "")) },
        modifier,
    )
}

/** Browsing servers and downloading from them. */
@Composable
private fun ServersTab(
    folderStates: SaveableStateHolder,
    onPlay: (Server, List<SourceEntry>, startAt: Int) -> Unit,
    model: AppViewModel = viewModel(),
) {
    val state by model.state.collectAsStateWithLifecycle()
    val downloads by model.downloads.collectAsStateWithLifecycle()
    val context = LocalContext.current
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
    state.whatsNew?.takeUnless { state.isAskingForDownloadFolder }?.let {
        WhatsNewDialog(it, onDownload = model::downloadNew, onSkip = model::skipNew, onClose = model::closeNew)
    }
    if (state.isAskingForDownloadFolder) {
        ChooseFolderDialog(onChoose = pickFolder, onCancel = model::cancelDownloadFolder)
    }

    Column(Modifier.fillMaxSize()) {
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
                onSearchVpn = model::setVpnSearch,
                onAddNetwork = model::addVpnNetwork,
                modifier = content,
            )
            is Screen.LogIn -> LoginScreen(screen, model::logIn, model::trustServer, model::distrustServer, content)
            is Screen.Browser -> BrowserScreen(
                screen,
                isDefault = state.defaultFolder?.isAt(screen) == true,
                hasSaveFolder = state.downloadFolder != null,
                state.onDevice,
                downloads,
                folderStates,
                BrowserActions(
                    onBack = model::back,
                    onOpen = model::openFolder,
                    onPlay = { model.play(it, onPlay) },
                    onPlayAll = { model.playCurrentFolder(onPlay) },
                    onDownload = model::download,
                    onDownloadAll = model::downloadCurrentFolder,
                    onFindNew = model::findNew,
                    onToggleDefault = {
                        val message = if (model.toggleDefault()) R.string.default_set else R.string.default_cleared
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    },
                    onRefresh = model::refresh,
                    onShowDownloads = { model.showDownloads(true) },
                    onChooseFolder = pickFolder,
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
