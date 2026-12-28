package io.github.slackin.slapster.player

import android.database.ContentObserver
import androidx.core.net.toUri
import io.github.slackin.slapster.SlapsterApplication
import io.github.slackin.slapster.transfer.StorageException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Everything that Android's media index keeps track of. */
private val MEDIA = "content://media/external".toUri()

/**
 * Keeps the library at hand for cars, also while the app is closed. Android's
 * Bluetooth gives up on a folder after three seconds, and starts and stops
 * [PlaybackService] for every single one.
 */
class CarLibrary(private val app: SlapsterApplication) {
    private val lock = Mutex()
    private var tree: MusicTree? = null

    /** The library that [tree] is made from. The app's screens can load a newer one. */
    private var music: MusicLibrary? = null
    private var isWatching = false

    @Volatile
    private var isOutdated = true

    @Volatile
    private var hasOldPlaylists = false

    /** Starts reading, so that it's ready by the time that it's needed. */
    fun prepare() {
        app.background.launch { tree()?.playlists }
    }

    /** Null without permission to read the music. */
    suspend fun tree(): MusicTree? {
        if (!app.mediaIndex.hasAccess(MediaKind.MUSIC)) return null
        // Goes on when a car stops waiting, so that it's there when the user tries again.
        return app.background.async { lock.withLock(action = ::read) }.await()
    }

    fun playlistsChanged() {
        hasOldPlaylists = true
    }

    private fun read(): MusicTree {
        if (!isWatching) watch()
        val shown = app.music
        val current = tree
        if (current != null && !isOutdated && !hasOldPlaylists && shown === music) return current
        val latest = shown?.takeUnless { isOutdated }
        isOutdated = false
        hasOldPlaylists = false
        val library = latest ?: MusicLibrary(app.mediaIndex.songs()).also { app.music = it }
        // Without storage there's no music yet, and Android doesn't always tell when it comes.
        if (library.songs.isEmpty()) isOutdated = true
        music = library
        val loadPlaylists = {
            try {
                app.playlists.load(library)
            } catch (_: StorageException) {
                emptyList()
            }
        }
        return MusicTree(library, loadPlaylists, app::getString).also { tree = it }
    }

    private fun watch() {
        isWatching = true
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                isOutdated = true
            }
        }
        app.contentResolver.registerContentObserver(MEDIA, /* notifyForDescendants = */ true, observer)
    }
}
