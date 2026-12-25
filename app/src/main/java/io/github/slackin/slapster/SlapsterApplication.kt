package io.github.slackin.slapster

import android.app.Application
import io.github.slackin.slapster.discovery.LocalNetwork
import io.github.slackin.slapster.login.SavedLogins
import io.github.slackin.slapster.player.MediaIndex
import io.github.slackin.slapster.player.PlaybackMemory
import io.github.slackin.slapster.transfer.DownloadQueue
import io.github.slackin.slapster.ui.ArtLoader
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
    val playbackMemory by lazy { PlaybackMemory(this) }
    val art by lazy { ArtLoader(this) }
    val downloads by lazy { DownloadQueue(this, settings, network) }
}
