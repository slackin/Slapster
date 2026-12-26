@file:OptIn(UnstableApi::class)

package io.github.slackin.slapster.player

import android.app.PendingIntent
import android.content.Intent
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.slackin.slapster.MainActivity
import io.github.slackin.slapster.SlapsterApplication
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
 * the media session.
 */
class PlaybackService : MediaSessionService() {
    private val scope = MainScope()
    private val app get() = application as SlapsterApplication
    private val memory get() = app.playbackMemory
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession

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
        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setBitmapLoader(CacheBitmapLoader(SongArtLoader(app, scope)))
            .setCallback(SessionCallback())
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

    private inner class SessionCallback : MediaSession.Callback {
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
        ): ListenableFuture<MediaItemsWithStartPosition> {
            val result = SettableFuture.create<MediaItemsWithStartPosition>()
            scope.launch {
                val queue = withContext(Dispatchers.IO) { loadQueue() }
                if (queue == null) {
                    result.setException(IllegalStateException("Nothing to resume"))
                } else {
                    val (items, saved) = queue
                    result.set(MediaItemsWithStartPosition(items.mapNotNull { it.withFile(isOwnApp = true) }, saved.index, saved.positionMs))
                }
            }
            return result
        }

        private fun loadQueue(): Pair<List<MediaItem>, SavedQueue>? {
            val index = app.mediaIndex
            if (!index.hasAccess(MediaKind.MUSIC)) return null
            val library = MusicLibrary(index.songs()).also { app.music = it }
            val saved = memory.loadQueue()?.onlyExisting(library) ?: return null
            return saved.toMediaItems(library) to saved
        }
    }
}
