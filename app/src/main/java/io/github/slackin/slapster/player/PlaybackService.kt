@file:OptIn(UnstableApi::class)

package io.github.slackin.slapster.player

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.slackin.slapster.MainActivity
import io.github.slackin.slapster.R
import io.github.slackin.slapster.SlapsterApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FADE_MS = 10_000L
private const val FADE_STEPS = 50
private const val SAVE_INTERVAL_MS = 10_000L

/** Stops trying after this many unplayable files in a row. */
private const val MAX_SKIPS = 5

/**
 * Plays music and videos, also while the app is closed. Android shows its
 * notification and lock screen controls, and headset buttons reach it, through
 * the media session. Cars can browse the music in [CarLibrary] over Bluetooth.
 */
class PlaybackService : MediaLibraryService() {
    private val scope = MainScope()
    private val app get() = application as SlapsterApplication
    private val memory get() = app.playbackMemory
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession

    override fun onCreate() {
        super.onCreate()
        // FFmpeg is only used for sound the device can't decode itself.
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val music = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val files = MediaDataSource.Factory(this, app.serverConnections)
        player = ExoPlayer.Builder(this, renderers, DefaultMediaSourceFactory(files, MediaExtractors()))
            .setAudioAttributes(music, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.setShuffleOrder(StartFirstShuffle())
        player.audioSessionId = app.sound.audioSession
        app.sound.open()
        player.addListener(PlayerListener())

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.SHOW_PLAYER, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, SessionCallback())
            .setSessionActivity(openApp)
            .setBitmapLoader(CacheBitmapLoader(SongArtLoader(app, scope)))
            .build()

        scope.launch { app.sleepTimer.setting.collectLatest(::sleep) }
        scope.launch {
            while (isActive) {
                delay(SAVE_INTERVAL_MS)
                if (player.isPlaying) saveQueue()
            }
        }
    }

    override fun onGetSession(controllerInfo: ControllerInfo) = session

    override fun onDestroy() {
        saveQueue()
        scope.cancel()
        session.release()
        player.release()
        app.sound.release()
        app.background.launch { app.serverConnections.closeAll() }
        super.onDestroy()
    }

    /** Waits for the timer, and stops playing gently. */
    private suspend fun sleep(setting: SleepSetting) {
        player.pauseAtEndOfMediaItems = setting == SleepSetting.EndOfSong
        if (setting !is SleepSetting.At) return
        delay(setting.remainingMs - FADE_MS)
        try {
            for (step in FADE_STEPS downTo 1) {
                player.volume = step.toFloat() / FADE_STEPS
                delay(minOf(FADE_MS, setting.remainingMs) / step)
            }
            player.pause()
            app.sleepTimer.turnOff()
        } finally {
            player.volume = 1f
        }
    }

    private fun saveQueue() {
        val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        if (items.isEmpty() || !items.all { it.isMusic }) return
        memory.saveQueue(SavedQueue(items.map { it.mediaId }, player.currentMediaItemIndex, player.currentPosition))
    }

    private inner class PlayerListener : Player.Listener {
        private var skips = 0

        /** The session hears of this after us, because it's made later. */
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val window = Timeline.Window()
            val places = (0 until timeline.windowCount).map { timeline.getWindow(it, window).uid to window.mediaItem.mediaId }
            QueueNumbers.update(places.map { it.first }, places.map { it.second })
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED,
                )
            ) {
                saveQueue()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) app.sleepTimer.turnOff()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Keeping Wi-Fi awake costs power, so only when it's needed.
            player.setWakeMode(if (mediaItem?.serverFile != null) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) skips = 0
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (shuffleModeEnabled) {
                player.setShuffleOrder(StartFirstShuffle(player.mediaItemCount, player.currentMediaItemIndex))
            }
        }

        /** Moves on, for example past a song that was deleted. */
        override fun onPlayerError(error: PlaybackException) {
            if (!player.hasNextMediaItem() || ++skips > MAX_SKIPS) return
            player.seekToNextMediaItem()
            player.prepare()
        }
    }

    /**
     * Whether an app may see what music there is: the system, which includes Bluetooth,
     * and apps that are allowed to read the music anyway.
     */
    private fun mayBrowse(browser: ControllerInfo): Boolean =
        browser.isTrusted || browser.uid in listOf(Process.myUid(), Process.SYSTEM_UID, Process.BLUETOOTH_UID) ||
            packageManager.checkPermission(MediaIndex.permissionFor(MediaKind.MUSIC), browser.packageName) ==
            PackageManager.PERMISSION_GRANTED

    private inner class SessionCallback : MediaLibrarySession.Callback {
        /** When a song of the queue is picked in a BMW, it pauses first, and then only says which song. */
        override fun onPlayerCommandRequest(session: MediaSession, controller: ControllerInfo, playerCommand: Int): Int {
            if (playerCommand == Player.COMMAND_SEEK_TO_MEDIA_ITEM && controller.uid == Process.BLUETOOTH_UID) {
                // This is asked before the player goes to the song.
                scope.launch { Util.handlePlayButtonAction(player) }
            }
            return super.onPlayerCommandRequest(session, controller, playerCommand)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!mayBrowse(browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            app.carLibrary.prepare()
            val root = TreeEntry(MusicTree.ROOT, getString(R.string.app_name), isFolder = true)
            return Futures.immediateFuture(LibraryResult.ofItem(root.toMediaItem(), params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = answer(browser) {
            app.carLibrary.tree()?.folder(mediaId)?.let { LibraryResult.ofItem(it.toMediaItem(), null) }
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = answer(browser) {
            // The first level has to be there even before the user allows reading music.
            val entries = if (parentId == MusicTree.ROOT) {
                MusicTree.top(::getString)
            } else {
                app.carLibrary.tree()?.children(parentId)
            }
            val start = page.toLong() * pageSize
            entries?.let {
                val shown = if (start >= it.size) emptyList() else it.drop(start.toInt()).take(pageSize)
                LibraryResult.ofItemList(shown.map(TreeEntry::toMediaItem), params)
            }
        }

        /** Answers with what [find] returns, or with an error if that's null. */
        private fun <T : Any> answer(
            browser: ControllerInfo,
            find: suspend () -> LibraryResult<T>?,
        ): ListenableFuture<LibraryResult<T>> {
            if (!mayBrowse(browser)) return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
            return future { withContext(Dispatchers.IO) { find() } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE) }
        }

        /** Plays the whole list that something was chosen from in a car. */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaItemsWithStartPosition> {
            val chosen = mediaItems.singleOrNull()?.mediaId?.takeIf(MusicTree::has)
                ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            return future {
                val selection = checkNotNull(withContext(Dispatchers.IO) { app.carLibrary.tree()?.select(chosen) }) { "It's gone" }
                if (selection.isShuffled) player.shuffleModeEnabled = true
                val songs = selection.songs.mapNotNull { it.toMediaItem().withFile(isOwnApp = false) }
                MediaItemsWithStartPosition(songs, selection.startAt, C.TIME_UNSET)
            }
        }

        private fun <T> future(find: suspend () -> T): ListenableFuture<T> {
            val result = SettableFuture.create<T>()
            scope.launch {
                try {
                    result.set(find())
                } catch (e: CancellationException) {
                    result.cancel(false)
                    throw e
                } catch (e: IllegalStateException) {
                    result.setException(e)
                }
            }
            return result
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = Futures.immediateFuture(
            mediaItems.mapNotNull { it.withFile(isOwnApp = controller.uid == Process.myUid()) },
        )

        /** Continues the last queue, for example when Play is pressed on a headset. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaItemsWithStartPosition> = future {
            val (items, saved) = checkNotNull(withContext(Dispatchers.IO) { loadQueue() }) { "Nothing to resume" }
            MediaItemsWithStartPosition(items.mapNotNull { it.withFile(isOwnApp = true) }, saved.index, saved.positionMs)
        }

        private fun loadQueue(): Pair<List<MediaItem>, SavedQueue>? {
            val index = app.mediaIndex
            if (!index.hasAccess(MediaKind.MUSIC)) return null
            val library = MusicLibrary(index.songs()).also { if (it.songs.isNotEmpty()) app.music = it }
            val saved = memory.loadQueue()?.onlyExisting(library) ?: return null
            return saved.toMediaItems(library) to saved
        }
    }
}
