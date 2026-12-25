@file:OptIn(UnstableApi::class)

package io.github.slackin.slapster.ui

import android.content.pm.ActivityInfo
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import io.github.slackin.slapster.PlayerState
import io.github.slackin.slapster.PlayerViewModel
import io.github.slackin.slapster.PlayingVideo
import io.github.slackin.slapster.R
import io.github.slackin.slapster.art.art
import io.github.slackin.slapster.player.Video

private const val STILL_PX = 320

@Composable
fun VideosScreen(videos: List<Video>?, model: PlayerViewModel, modifier: Modifier = Modifier) {
    Column(modifier) {
        Header(stringResource(R.string.videos))
        if (videos == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (videos?.isEmpty() == true) Message(stringResource(R.string.no_videos))
        LazyColumn {
            items(videos.orEmpty(), key = { it.id }) { video ->
                val watched = model.videoPosition(video)
                ListItem(
                    headlineContent = { Text(video.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(formatTime(video.durationMs))
                            if (watched > 0 && video.durationMs > 0) {
                                LinearProgressIndicator(
                                    { watched.toFloat() / video.durationMs },
                                    Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp),
                                    drawStopIndicator = {},
                                )
                            }
                        }
                    },
                    leadingContent = { Art(video.art, STILL_PX, R.drawable.ic_video, Modifier.size(96.dp, 54.dp)) },
                    modifier = Modifier.clickable { model.playVideo(video) },
                )
            }
        }
    }
}

/** Fills the screen, turned to suit the video. */
@Composable
fun VideoPlayerScreen(video: PlayingVideo, state: PlayerState, model: PlayerViewModel) {
    var areControlsVisible by remember { mutableStateOf(false) }
    BackHandler(onBack = model::closeVideo)
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.pauseVideo() }
    FullScreen(isLandscape = video.isLandscape)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { context ->
                PlayerView(context).apply {
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowSubtitleButton(true)
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { areControlsVisible = it == View.VISIBLE },
                    )
                    player = model.controller
                    showController()
                }
            },
            update = { it.keepScreenOn = state.isPlaying },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )
        if (areControlsVisible) {
            Box(Modifier.background(Color.Black.copy(alpha = 0.5f)).systemBarsPadding()) {
                Header(video.title, onBack = model::closeVideo)
            }
        }
        if (state.error != null) {
            Text(
                stringResource(state.error),
                Modifier.align(Alignment.BottomCenter).padding(24.dp).background(Color.Black.copy(alpha = 0.7f)).padding(8.dp),
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Hides the system bars and sets the orientation, until this leaves the screen. */
@Composable
private fun FullScreen(isLandscape: Boolean) {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity, isLandscape) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        activity.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}
