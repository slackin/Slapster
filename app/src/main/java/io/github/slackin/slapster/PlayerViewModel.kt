package io.github.slackin.slapster

import android.app.Application
import android.content.ComponentName
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import io.github.slackin.slapster.player.AlbumArtist
import io.github.slackin.slapster.player.MediaKind
import io.github.slackin.slapster.player.MusicLibrary
import io.github.slackin.slapster.player.PlaybackService
import io.github.slackin.slapster.player.Song
import io.github.slackin.slapster.player.Video
import io.github.slackin.slapster.player.onlyExisting
import io.github.slackin.slapster.player.songId
import io.github.slackin.slapster.player.toMediaItem
import io.github.slackin.slapster.player.videoId
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A page of the Music tab. */
sealed interface MusicPage {
    data object Home : MusicPage
    data object Search : MusicPage
    data class ArtistPage(val artist: AlbumArtist) : MusicPage
    data class AlbumPage(val id: String) : MusicPage
    data class FolderPage(val path: String) : MusicPage
}

data class LibraryState(
    val canReadMusic: Boolean = false,
    val canReadVideos: Boolean = false,
    /** Null while loading. */
    val music: MusicLibrary? = null,
    val videos: List<Video>? = null,
    /** The page shown is the last. */
    val pages: List<MusicPage> = listOf(MusicPage.Home),
)

data class QueuedSong(
    /** Its place in the player's list, which is different from its place in the queue when shuffled. */
    val playerIndex: Int,
    val title: String,
    val artist: String?,
)

data class PlayerState(
    val songId: Long? = null,
    val title: String = "",
    val artist: String? = null,
    val album: String? = null,
    val isPlaying: Boolean = false,
    /** Whether the Play button should show Pause, which includes loading. */
    val wantsToPlay: Boolean = false,
    val durationMs: Long = 0,
    val isShuffled: Boolean = false,
    @param:Player.RepeatMode val repeatMode: Int = Player.REPEAT_MODE_OFF,
    /** In playing order. */
    val queue: List<QueuedSong> = emptyList(),
    val queueIndex: Int = 0,
    @param:StringRes val error: Int? = null,
    /** Set while the video screen is open. */
    val video: Video? = null,
    val isFullScreen: Boolean = false,
)

class PlayerViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as SlapsterApplication
    private val index = app.mediaIndex
    private val memory = app.playbackMemory

    private val _library = MutableStateFlow(LibraryState())
    val library = _library.asStateFlow()

    private val _state = MutableStateFlow(PlayerState())
    val state = _state.asStateFlow()

    private val watching = mutableMapOf<MediaKind, Job>()

    private val controllerFuture = MediaController.Builder(
        application,
        SessionToken(application, ComponentName(application, PlaybackService::class.java)),
    ).buildAsync()

    /** Null until connected to [PlaybackService]. */
    var controller: MediaController? = null
        private set

    init {
        controllerFuture.addListener(
            {
                controller = try {
                    controllerFuture.get()
                } catch (_: ExecutionException) {
                    null
                } catch (_: java.util.concurrent.CancellationException) {
                    null
                }
                controller?.addListener(PlayerListener())
                restoreMusic()
                showPlayerState()
            },
            ContextCompat.getMainExecutor(application),
        )
        checkAccess()
    }

    // Library

    /** Starts reading the library once the user allows it. */
    fun checkAccess() {
        val canReadMusic = index.hasAccess(MediaKind.MUSIC)
        val canReadVideos = index.hasAccess(MediaKind.VIDEO)
        _library.update { it.copy(canReadMusic = canReadMusic, canReadVideos = canReadVideos) }
        if (canReadMusic) {
            watch(MediaKind.MUSIC) {
                val music = MusicLibrary(index.songs())
                _library.update { it.copy(music = music) }
                withContext(Dispatchers.Main) { restoreMusic() }
            }
        }
        if (canReadVideos) {
            watch(MediaKind.VIDEO) {
                val videos = index.videos()
                _library.update { it.copy(videos = videos) }
            }
        }
    }

    /** Runs [load] now, and again whenever files change, but not constantly during downloads. */
    private fun watch(kind: MediaKind, load: suspend () -> Unit) {
        if (kind in watching) return
        watching[kind] = viewModelScope.launch(Dispatchers.IO) {
            load()
            index.changes(kind).conflate().collect {
                delay(RELOAD_INTERVAL_MS)
                load()
            }
        }
    }

    fun openPage(page: MusicPage) = _library.update { it.copy(pages = it.pages + page) }

    fun closePage() = _library.update { it.copy(pages = it.pages.dropLast(1).ifEmpty { listOf(MusicPage.Home) }) }

    fun goHome() = _library.update { it.copy(pages = listOf(MusicPage.Home)) }

    // Music

    fun play(songs: List<Song>, startAt: Int = 0) = start(songs, startAt, isShuffled = null)

    fun playInOrder(songs: List<Song>) = start(songs, 0, isShuffled = false)

    fun shuffle(songs: List<Song>) {
        if (songs.isNotEmpty()) start(songs, songs.indices.random(), isShuffled = true)
    }

    private fun start(songs: List<Song>, startAt: Int, isShuffled: Boolean?) {
        val controller = controller ?: return
        if (songs.isEmpty()) return
        if (isShuffled != null) controller.shuffleModeEnabled = isShuffled
        controller.setMediaItems(songs.map { it.toMediaItem() }, startAt, 0)
        controller.prepare()
        controller.play()
    }

    fun playNext(songs: List<Song>) = add(songs) { it.currentMediaItemIndex + 1 }

    fun addToQueue(songs: List<Song>) = add(songs) { it.mediaItemCount }

    private fun add(songs: List<Song>, where: (Player) -> Int) {
        val controller = controller ?: return
        if (controller.mediaItemCount == 0) {
            play(songs)
        } else {
            controller.addMediaItems(where(controller), songs.map { it.toMediaItem() })
        }
    }

    fun playOrPause() {
        val controller = controller ?: return
        if (controller.playWhenReady && controller.playbackState != Player.STATE_IDLE) {
            controller.pause()
            return
        }
        if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
        if (controller.playbackState == Player.STATE_ENDED) controller.seekToDefaultPosition()
        controller.play()
    }

    fun next() = controller?.seekToNext()

    /** Goes back to the start of the song first, unless it only just started. */
    fun previous() = controller?.seekToPrevious()

    fun seekTo(positionMs: Long) = controller?.seekTo(positionMs)

    fun jumpTo(queued: QueuedSong) {
        val controller = controller ?: return
        controller.seekToDefaultPosition(queued.playerIndex)
        if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
        controller.play()
    }

    fun toggleShuffle() {
        controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    }

    fun changeRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    fun positionMs(): Long = controller?.currentPosition ?: 0

    fun showFullScreen(show: Boolean) = _state.update { it.copy(isFullScreen = show) }

    /** Puts the last music queue back, paused, when nothing else is loaded. */
    private fun restoreMusic() {
        val controller = controller ?: return
        val music = _library.value.music ?: return
        val isVideoLeftOver = _state.value.video == null && controller.currentMediaItem?.videoId != null
        if (controller.mediaItemCount > 0 && !isVideoLeftOver) return
        val saved = memory.loadQueue()?.onlyExisting(music)
        if (saved == null) {
            if (isVideoLeftOver) controller.clearMediaItems()
            return
        }
        // Not prepared until played, so that Android doesn't show a notification yet.
        controller.stop()
        controller.playWhenReady = false
        controller.setMediaItems(
            saved.songIds.mapNotNull { music.song(it)?.toMediaItem() },
            saved.index,
            saved.positionMs,
        )
    }

    // Videos

    fun playVideo(video: Video) {
        val controller = controller ?: return
        _state.update { it.copy(video = video, isFullScreen = false) }
        controller.setMediaItem(video.toMediaItem(), memory.videoPosition(video.id))
        controller.prepare()
        controller.play()
    }

    fun videoPosition(video: Video): Long = memory.videoPosition(video.id)

    /** Videos stop when the app isn't visible. Music goes on. */
    fun pauseVideo() {
        if (_state.value.video == null) return
        controller?.pause()
        saveVideoPosition()
    }

    fun closeVideo() {
        pauseVideo()
        _state.update { it.copy(video = null) }
        restoreMusic()
    }

    private fun saveVideoPosition() {
        val controller = controller ?: return
        val id = controller.currentMediaItem?.videoId ?: return
        val duration = controller.duration
        if (duration != C.TIME_UNSET) memory.saveVideoPosition(id, controller.currentPosition, duration)
    }

    // What the player is doing

    private inner class PlayerListener : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = showPlayerState()
    }

    private fun showPlayerState() {
        val controller = controller ?: return
        val item = controller.currentMediaItem
        val tags = item?.mediaMetadata
        val queue = queueOf(controller)
        _state.update { old ->
            old.copy(
                songId = item?.songId,
                title = tags?.title?.toString().orEmpty(),
                artist = tags?.artist?.toString(),
                album = tags?.albumTitle?.toString(),
                isPlaying = controller.isPlaying,
                wantsToPlay = controller.playWhenReady &&
                    controller.playbackState in listOf(Player.STATE_BUFFERING, Player.STATE_READY),
                durationMs = controller.duration.takeIf { it != C.TIME_UNSET } ?: songDuration(item?.songId),
                isShuffled = controller.shuffleModeEnabled,
                repeatMode = controller.repeatMode,
                queue = queue,
                queueIndex = queue.indexOfFirst { it.playerIndex == controller.currentMediaItemIndex }.coerceAtLeast(0),
                error = controller.playerError?.let(::describe) ?: unsupportedTrack(controller),
                isFullScreen = old.isFullScreen && item?.songId != null,
            )
        }
    }

    private fun songDuration(id: Long?): Long = id?.let { _library.value.music?.song(it)?.durationMs } ?: 0

    private fun queueOf(player: Player): List<QueuedSong> {
        val timeline = player.currentTimeline
        if (timeline.isEmpty || player.currentMediaItem?.songId == null) return emptyList()
        val isShuffled = player.shuffleModeEnabled
        return generateSequence(timeline.getFirstWindowIndex(isShuffled)) { index ->
            timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, isShuffled).takeIf { it != C.INDEX_UNSET }
        }.map { index ->
            val tags = player.getMediaItemAt(index).mediaMetadata
            QueuedSong(index, tags.title?.toString().orEmpty(), tags.artist?.toString())
        }.toList()
    }

    @StringRes
    private fun describe(error: PlaybackException): Int = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
            R.string.error_file_gone
        else -> R.string.error_cannot_play
    }

    /** A film can play without its sound or picture if the device can't decode that part. */
    @StringRes
    private fun unsupportedTrack(player: Player): Int? {
        val tracks = player.currentTracks
        return when {
            tracks.isEmpty -> null
            tracks.containsType(C.TRACK_TYPE_VIDEO) && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO) ->
                R.string.error_no_picture
            tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO) ->
                R.string.error_no_sound
            else -> null
        }
    }

    override fun onCleared() = MediaController.releaseFuture(controllerFuture)

    private companion object {
        const val RELOAD_INTERVAL_MS = 2_000L
    }
}

