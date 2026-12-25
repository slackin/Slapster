package io.github.slackin.slapster

import android.app.Application
import io.github.slackin.slapster.discovery.LocalNetwork
import io.github.slackin.slapster.files.FileJobs
import io.github.slackin.slapster.login.SavedLogins
import io.github.slackin.slapster.login.ServerLogins
import io.github.slackin.slapster.player.MediaIndex
import io.github.slackin.slapster.player.PlaybackMemory
import io.github.slackin.slapster.player.Playlists
import io.github.slackin.slapster.player.SleepTimer
import io.github.slackin.slapster.player.SoundEffects
import io.github.slackin.slapster.source.ServerConnections
import io.github.slackin.slapster.transfer.DownloadQueue
import io.github.slackin.slapster.transfer.DownloadStore
import io.github.slackin.slapster.transfer.SeenFiles
import io.github.slackin.slapster.ui.ArtLoader
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds what the screens and services share. */
class SlapsterApplication : Application() {
    /** For short work that must finish even if the screen that started it closes. */
    val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settings by lazy { Settings(this) }
    val savedLogins by lazy { SavedLogins(this) }
    val network by lazy { LocalNetwork(this) }
    val mediaIndex by lazy { MediaIndex(this) }
    val playlists by lazy { Playlists(this, settings, mediaIndex) }
    val playbackMemory by lazy { PlaybackMemory(this) }
    val sound by lazy { SoundEffects(this) }
    val sleepTimer by lazy { SleepTimer() }
    val seenFiles by lazy { SeenFiles(File(filesDir, "seen")) }
    val art by lazy { ArtLoader(this) }
    val logins by lazy { ServerLogins(savedLogins::load, savedLogins::forget) }

    /** For playing straight from servers. Browsing and downloading have connections of their own. */
    val serverConnections by lazy { ServerConnections(logins, beforeConnect = { network.use() }) }
    val fileJobs by lazy { FileJobs(this, background) }
    val downloads by lazy {
        DownloadQueue(this, settings, network, logins, DownloadStore(File(filesDir, "downloads.json")), background)
    }
}
