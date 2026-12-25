package io.github.slackin.slapster.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import io.github.slackin.slapster.PlayerState
import io.github.slackin.slapster.PlayerViewModel
import io.github.slackin.slapster.R
import io.github.slackin.slapster.SlapsterApplication
import io.github.slackin.slapster.art.ArtSource
import kotlinx.coroutines.delay

private const val COVER_PX = 600
private const val THUMBNAIL_PX = 160
private const val POSITION_INTERVAL_MS = 500L

private enum class Part(@param:StringRes val title: Int) {
    PLAYER(R.string.now_playing),
    QUEUE(R.string.queue),
    EQUALIZER(R.string.equalizer),
}

/** Follows the position while playing and visible. Seeking and changing songs show right away. */
@Composable
private fun position(state: PlayerState, model: PlayerViewModel): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val position by produceState(model.positionMs(), state, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = model.positionMs()
            while (state.isPlaying) {
                delay(POSITION_INTERVAL_MS)
                value = model.positionMs()
            }
        }
    }
    return position
}

private fun PlayerState.fraction(positionMs: Long): Float =
    if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

/** The bar above the tabs. Shows nothing until there is something to play. */
@Composable
fun MiniPlayer(state: PlayerState, art: ArtSource?, model: PlayerViewModel) {
    if (!state.hasMusic) return
    val position = position(state, model)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.clickable { model.showFullScreen(true) }) {
            LinearProgressIndicator({ state.fraction(position) }, Modifier.fillMaxWidth().height(2.dp), drawStopIndicator = {})
            Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(state, art, THUMBNAIL_PX, Modifier.size(44.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    OneLine(state.title)
                    if (state.error != null) {
                        Text(stringResource(state.error), color = MaterialTheme.colorScheme.error, maxLines = 1)
                    } else {
                        Text(
                            state.artist.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                PlayIcon(state, model)
                ActionIcon(R.drawable.ic_next, R.string.next) { model.next() }
            }
        }
    }
}

@Composable
private fun PlayIcon(state: PlayerState, model: PlayerViewModel) {
    if (state.wantsToPlay) {
        ActionIcon(R.drawable.ic_pause, R.string.pause, model::playOrPause)
    } else {
        ActionIcon(R.drawable.ic_play, R.string.play, model::playOrPause)
    }
}

@Composable
fun NowPlayingScreen(state: PlayerState, art: ArtSource?, model: PlayerViewModel, modifier: Modifier = Modifier) {
    var part by rememberSaveable { mutableStateOf(Part.PLAYER) }
    var isTimerOpen by rememberSaveable { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext as SlapsterApplication
    val back = { if (part == Part.PLAYER) model.showFullScreen(false) else part = Part.PLAYER }
    BackHandler(onBack = back)
    if (isTimerOpen) SleepTimerDialog(app.sleepTimer, onClose = { isTimerOpen = false })

    Column(modifier) {
        Header(stringResource(part.title), sleepLabel(app.sleepTimer), onBack = back) {
            when (part) {
                Part.PLAYER -> {
                    ActionIcon(R.drawable.ic_queue, R.string.queue) { part = Part.QUEUE }
                    Menu(
                        R.string.sleep_timer to { isTimerOpen = true },
                        R.string.equalizer to { part = Part.EQUALIZER },
                    )
                }
                Part.QUEUE -> TextButton(model::saveQueueAsPlaylist) { Text(stringResource(R.string.save_as_playlist)) }
                Part.EQUALIZER -> Unit
            }
        }
        when (part) {
            Part.PLAYER -> Unit
            Part.QUEUE -> return@Column Queue(state, model)
            Part.EQUALIZER -> return@Column Equalizer(app.sound)
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
            if (maxWidth > maxHeight) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(state, art, COVER_PX, Modifier.fillMaxHeight().padding(vertical = 8.dp).aspectRatio(1f))
                    Column(Modifier.weight(1f)) { Controls(state, model) }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Cover(
                        state,
                        art,
                        COVER_PX,
                        Modifier.weight(1f, fill = false).aspectRatio(1f, matchHeightConstraintsFirst = true),
                    )
                    Controls(state, model)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

/** Music from a server isn't in Android's index, so its cover comes from the file itself. */
@Composable
private fun Cover(state: PlayerState, art: ArtSource?, size: Int, modifier: Modifier) {
    val cover = state.cover
    if (state.songId == null && cover != null) {
        val picture = remember(cover) { BitmapFactory.decodeByteArray(cover, 0, cover.size)?.asImageBitmap() }
        if (picture != null) {
            Image(picture, null, modifier.clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
            return
        }
    }
    Art(art, size, R.drawable.ic_music, modifier)
}

@Composable
private fun Controls(state: PlayerState, model: PlayerViewModel) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(state.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 2)
        Text(
            listOfNotNull(state.artist, state.album).joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
        if (state.error != null) Text(stringResource(state.error), color = MaterialTheme.colorScheme.error)
    }
    SeekBar(state, model)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Toggle(R.drawable.ic_shuffle, R.string.shuffle, state.isShuffled, model::toggleShuffle)
        ActionIcon(R.drawable.ic_previous, R.string.previous) { model.previous() }
        FilledIconButton(model::playOrPause, Modifier.size(64.dp)) {
            Icon(
                painterResource(if (state.wantsToPlay) R.drawable.ic_pause else R.drawable.ic_play),
                stringResource(if (state.wantsToPlay) R.string.pause else R.string.play),
                Modifier.size(32.dp),
            )
        }
        ActionIcon(R.drawable.ic_next, R.string.next) { model.next() }
        when (state.repeatMode) {
            Player.REPEAT_MODE_ONE -> Toggle(R.drawable.ic_repeat_one, R.string.repeat_one, true, model::changeRepeat)
            Player.REPEAT_MODE_ALL -> Toggle(R.drawable.ic_repeat, R.string.repeat_all, true, model::changeRepeat)
            else -> Toggle(R.drawable.ic_repeat, R.string.repeat_off, false, model::changeRepeat)
        }
    }
}

@Composable
private fun SeekBar(state: PlayerState, model: PlayerViewModel) {
    val position = position(state, model)
    // While dragging, the bar follows the finger instead of the song.
    var dragged by remember(state.songId) { mutableStateOf<Float?>(null) }
    val fraction = dragged ?: state.fraction(position)
    Slider(
        value = fraction,
        onValueChange = { dragged = it },
        onValueChangeFinished = {
            dragged?.let { model.seekTo((it * state.durationMs).toLong()) }
            dragged = null
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        val shown = dragged?.let { (it * state.durationMs).toLong() } ?: position
        Text(formatTime(shown), style = MaterialTheme.typography.bodySmall)
        Text(formatTime(state.durationMs), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Queue(state: PlayerState, model: PlayerViewModel) {
    LazyColumn(state = rememberLazyListState(initialFirstVisibleItemIndex = state.queueIndex)) {
        items(state.queue, key = { it.playerIndex }) { song ->
            val isCurrent = song == state.queue.getOrNull(state.queueIndex)
            ListItem(
                headlineContent = {
                    Text(
                        song.title,
                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                },
                supportingContent = song.artist?.let { { OneLine(it) } },
                modifier = Modifier.clickable { model.jumpTo(song) },
            )
        }
    }
}

@Composable
private fun Toggle(icon: Int, label: Int, isOn: Boolean, onClick: () -> Unit) {
    IconButton(onClick) {
        Icon(
            painterResource(icon),
            stringResource(label),
            tint = if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
