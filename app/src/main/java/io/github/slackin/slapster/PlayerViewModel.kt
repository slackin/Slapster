package io.github.slackin.slapster

import android.app.Application
import android.content.ComponentName
import android.content.IntentSender
import android.net.Uri
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import io.github.slackin.slapster.player.AlbumArtist
import io.github.slackin.slapster.player.DeleteResult
import io.github.slackin.slapster.player.MediaKind
import io.github.slackin.slapster.player.MusicLibrary
import io.github.slackin.slapster.player.PlaybackService
import io.github.slackin.slapster.player.Playlist
import io.github.slackin.slapster.player.PlaylistEntry
import io.github.slackin.slapster.player.Playlists
import io.github.slackin.slapster.player.ServerFile
import io.github.slackin.slapster.player.Song
import io.github.slackin.slapster.player.Video
import io.github.slackin.slapster.player.isMusic
import io.github.slackin.slapster.player.isVideo
import io.github.slackin.slapster.player.onlyExisting
import io.github.slackin.slapster.player.songId
import io.github.slackin.slapster.player.toMediaItem
import io.github.slackin.slapster.player.toMediaItems
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.isVideo
import io.github.slackin.slapster.transfer.StorageException
import io.github.slackin.slapster.transfer.safeFileName
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A page of the Music tab. */
sealed interface MusicPage {
    data object Home : MusicPage
    data object Search : MusicPage
    data class ArtistPage(val artist: AlbumArtist) : MusicPage
    data class AlbumPage(val id: String) : MusicPage
    data class FolderPage(val path: String) : MusicPage
    data class PlaylistPage(val id: String) : MusicPage
    data object Covers : MusicPage
    data object About : MusicPage

    /** The text of a file in the "licenses" assets. */
    data class LicensePage(val file: String) : MusicPage
}

/** What is being asked about playlists. */
sealed interface PlaylistDialog {
    data class AddTo(val songs: List<Song>) : PlaylistDialog
    data class Create(val songs: List<Song>) : PlaylistDialog
    data class Rename(val playlist: Playlist) : PlaylistDialog
    data class Delete(val playlist: Playlist) : PlaylistDialog

    /** Playlists are kept in the save folder, so there has to be one. */
    data class ChooseFolder(val next: PlaylistDialog) : PlaylistDialog
}

data class LibraryState(
    val canReadMusic: Boolean = false,
    val canReadVideos: Boolean = false,
    /** Null while loading. */
    val music: MusicLibrary? = null,
    val videos: List<Video>? = null,
    val playlists: List<Playlist> = emptyList(),
    val dialog: PlaylistDialog? = null,
    /** Android's own question about deleting a playlist, to be shown once. */
    val consentRequest: IntentSender? = null,
    /** Shown once, briefly. */
    @param:StringRes val notice: Int? = null,
    /** The page shown is the last. */
    val pages: List<MusicPage> = listOf(MusicPage.Home),
)

data class QueuedSong(
    /** Its place in the player's list, which is different from its place in the queue when shuffled. */
    val playerIndex: Int,
    val songId: Long?,
    val title: String,
    val artist: String?,
)

data class PlayingVideo(val mediaId: String, val title: String, val isLandscape: Boolean)

data class PlayerState(
    /** Whether there is music to show, on the device or from a server. */
    val hasMusic: Boolean = false,
    /** Null for music from a server. */
    val songId: Long? = null,
    /** The cover in the file that is playing. */
    val cover: ByteArray? = null,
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
    val video: PlayingVideo? = null,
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

    private val playlistLock = Mutex()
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
        app.art.lookAgain()
        if (canReadMusic) {
            watch(MediaKind.MUSIC) {
                val music = MusicLibrary(index.songs()).also { app.music = it }
                _library.update { it.copy(music = music) }
                loadPlaylists()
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

    // Covers

    val coverSearch = app.coverFinder.state

    fun findCovers() {
        _library.value.music?.let(app.coverFinder::start)
    }

    fun findCoversAgain() {
        _library.value.music?.let { music -> app.background.launch { app.coverFinder.startOver(music) } }
    }

    fun cancelCovers() = app.coverFinder.cancel()

    fun useCover(key: String, isUsed: Boolean) = app.coverFinder.setUsed(key, isUsed)

    // Playlists

    private suspend fun loadPlaylists() {
        val music = _library.value.music ?: return
        playlistLock.withLock {
            val playlists = try {
                app.playlists.load(music)
            } catch (_: StorageException) {
                emptyList()
            }
            val ids = playlists.map { it.id }.toSet()
            _library.update { state ->
                // The open one may be gone, or have another name.
                val pages = state.pages.filter { it !is MusicPage.PlaylistPage || it.id in ids }
                state.copy(playlists = playlists, pages = pages)
            }
        }
    }

    fun addToPlaylist(songs: List<Song>) {
        val hasOwn = _library.value.playlists.any { it.isOwn }
        ask(if (hasOwn) PlaylistDialog.AddTo(songs) else PlaylistDialog.Create(songs))
    }

    fun createPlaylist(songs: List<Song> = emptyList()) = ask(PlaylistDialog.Create(songs))

    fun saveQueueAsPlaylist() {
        val music = _library.value.music ?: return
        createPlaylist(_state.value.queue.mapNotNull { queued -> queued.songId?.let(music::song) })
    }

    fun ask(dialog: PlaylistDialog?) = _library.update {
        val savesFile = dialog != null && dialog !is PlaylistDialog.ChooseFolder && dialog !is PlaylistDialog.Delete
        val needsFolder = savesFile && !app.playlists.canCreate
        it.copy(dialog = if (needsFolder) PlaylistDialog.ChooseFolder(dialog) else dialog)
    }

    /** [uri] is null if the user backed out. */
    fun saveFolderPicked(uri: Uri?) {
        val next = (_library.value.dialog as? PlaylistDialog.ChooseFolder)?.next
        if (uri != null) app.settings.setDownloadFolder(uri)
        ask(if (uri != null) next else null)
    }

    /** Does what was asked for in the dialog that is open. */
    fun answer(name: String = "", playlist: Playlist? = null) {
        val dialog = _library.value.dialog ?: return
        ask(null)
        val isAdding = dialog is PlaylistDialog.Create || dialog is PlaylistDialog.AddTo
        changePlaylists(
            done = if (isAdding) R.string.playlist_saved else null,
            failed = if (dialog is PlaylistDialog.Delete) R.string.error_files else R.string.error_storage,
        ) {
            when (dialog) {
                is PlaylistDialog.Create -> create(name, dialog.songs)
                is PlaylistDialog.Rename -> rename(dialog.playlist, name)
                is PlaylistDialog.Delete -> when (val result = delete(dialog.playlist)) {
                    DeleteResult.Deleted -> notify(R.string.playlist_deleted)
                    is DeleteResult.NeedsConsent -> _library.update { it.copy(consentRequest = result.request) }
                    DeleteResult.NotAllowed -> notify(R.string.add_folder_first)
                }
                is PlaylistDialog.AddTo -> if (playlist != null) {
                    change(playlist, playlist.entries + dialog.songs.map { PlaylistEntry("", it) })
                }
                is PlaylistDialog.ChooseFolder -> Unit
            }
        }
    }

    fun consentRequestShown() = _library.update { it.copy(consentRequest = null) }

    /** Android has deleted the playlist by now, if the user agreed. */
    fun consentGiven(isAllowed: Boolean) {
        if (isAllowed) changePlaylists(done = R.string.playlist_deleted) {}
    }

    fun removeFromPlaylist(playlist: Playlist, position: Int) = changePlaylists {
        change(playlist, playlist.entries.filterIndexed { index, _ -> index != position })
    }

    fun moveInPlaylist(playlist: Playlist, position: Int, by: Int) {
        val target = position + by
        if (target !in playlist.entries.indices) return
        val entries = playlist.entries.toMutableList().apply { add(target, removeAt(position)) }
        changePlaylists { change(playlist, entries) }
    }

    private fun changePlaylists(
        @StringRes done: Int? = null,
        @StringRes failed: Int = R.string.error_storage,
        change: Playlists.() -> Unit,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                playlistLock.withLock { app.playlists.change() }
                app.carLibrary.playlistsChanged()
                if (done != null) notify(done)
            } catch (_: StorageException) {
                notify(failed)
            }
            loadPlaylists()
        }
    }

    private fun notify(@StringRes message: Int) = _library.update { it.copy(notice = message) }

    fun noticeShown() = _library.update { it.copy(notice = null) }

    fun goHome() = _library.update { it.copy(pages = listOf(MusicPage.Home)) }

    // Music

    fun play(songs: List<Song>, startAt: Int = 0) = start(songs, startAt, isShuffled = null)

    fun playInOrder(songs: List<Song>) = start(songs, 0, isShuffled = false)

    fun shuffle(songs: List<Song>) {
        if (songs.isNotEmpty()) start(songs, songs.indices.random(), isShuffled = true)
    }

    /** Plays files on a server without downloading them, except for those that are on the device anyway. */
    fun playFromServer(server: Server, files: List<SourceEntry>, startAt: Int) {
        if (files.isEmpty()) return notify(R.string.nothing_to_play)
        val file = files[startAt]
        if (file.isVideo) {
            val item = ServerFile(server, file).toMediaItem()
            playVideo(item, PlayingVideo(item.mediaId, file.name.substringBeforeLast('.'), isLandscape = true))
        } else {
            startItems(files.map { onDevice(it)?.toMediaItem() ?: ServerFile(server, it).toMediaItem() }, startAt, null)
        }
    }

    /** Plays a video, or a song and the other [songs] in its folder. Returns false if Android hasn't found it. */
    fun playFiles(songs: List<String>, startAt: String): Boolean {
        val video = _library.value.videos?.firstOrNull { it.path.equals(startAt, ignoreCase = true) }
        if (video != null) {
            playVideo(video)
            return true
        }
        val found = songs.mapNotNull { _library.value.music?.songAt(it) }
        val first = found.indexOfFirst { it.path.equals(startAt, ignoreCase = true) }
        if (first >= 0) play(found, first)
        return first >= 0
    }

    private fun onDevice(file: SourceEntry): Song? =
        _library.value.music?.songsNamed(safeFileName(file.name))?.firstOrNull { it.sizeBytes == file.sizeBytes }

    private fun start(songs: List<Song>, startAt: Int, isShuffled: Boolean?) =
        startItems(songs.map { it.toMediaItem() }, startAt, isShuffled)

    private fun startItems(items: List<MediaItem>, startAt: Int, isShuffled: Boolean?) {
        val controller = controller ?: return
        if (items.isEmpty()) return
        if (isShuffled != null) controller.shuffleModeEnabled = isShuffled
        controller.setMediaItems(items, startAt, 0)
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
        val isVideoLeftOver = _state.value.video == null && controller.currentMediaItem?.isVideo == true
        if (controller.mediaItemCount > 0 && !isVideoLeftOver) return
        val saved = memory.loadQueue()?.onlyExisting(music)
        if (saved == null) {
            if (isVideoLeftOver) controller.clearMediaItems()
            return
        }
        // Not prepared until played, so that Android doesn't show a notification yet.
        controller.stop()
        controller.playWhenReady = false
        controller.setMediaItems(saved.toMediaItems(music), saved.index, saved.positionMs)
    }

    // Videos

    fun playVideo(video: Video) {
        val item = video.toMediaItem()
        playVideo(item, PlayingVideo(item.mediaId, video.title, video.isLandscape))
    }

    private fun playVideo(item: MediaItem, video: PlayingVideo) {
        val controller = controller ?: return
        _state.update { it.copy(video = video, isFullScreen = false) }
        controller.setMediaItem(item, memory.videoPosition(item.mediaId))
        controller.prepare()
        controller.play()
    }

    fun videoPosition(video: Video): Long = memory.videoPosition(video.toMediaItem().mediaId)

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
        val item = controller.currentMediaItem?.takeIf { it.isVideo } ?: return
        val duration = controller.duration
        if (duration != C.TIME_UNSET) memory.saveVideoPosition(item.mediaId, controller.currentPosition, duration)
    }

    // What the player is doing

    private inner class PlayerListener : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = showPlayerState()
    }

    private fun showPlayerState() {
        val controller = controller ?: return
        val item = controller.currentMediaItem
        // Includes the tags of the file itself, once it has been opened.
        val tags = if (item == null) null else controller.mediaMetadata
        val size = controller.videoSize
        val queue = queueOf(controller)
        _state.update { old ->
            old.copy(
                hasMusic = item?.isMusic == true,
                songId = item?.songId,
                cover = tags?.artworkData,
                title = tags?.name.orEmpty(),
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
                isFullScreen = old.isFullScreen && item?.isMusic == true,
                video = if (size.width > 0) old.video?.copy(isLandscape = size.isLandscape) else old.video,
            )
        }
    }

    private fun songDuration(id: Long?): Long = id?.let { _library.value.music?.song(it)?.durationMs } ?: 0

    private fun queueOf(player: Player): List<QueuedSong> {
        val timeline = player.currentTimeline
        if (timeline.isEmpty || player.currentMediaItem?.isMusic != true) return emptyList()
        val isShuffled = player.shuffleModeEnabled
        return generateSequence(timeline.getFirstWindowIndex(isShuffled)) { index ->
            timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, isShuffled).takeIf { it != C.INDEX_UNSET }
        }.map { index ->
            val item = player.getMediaItemAt(index)
            val tags = item.mediaMetadata
            QueuedSong(index, item.songId, tags.name, tags.artist?.toString())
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

/** The title in the tags, or the file name for a file without them. */
private val MediaMetadata.name: String get() = (title ?: displayTitle)?.toString().orEmpty()

private val VideoSize.isLandscape: Boolean get() = width * pixelWidthHeightRatio >= height
