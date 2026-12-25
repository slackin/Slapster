package io.github.slackin.slapster

import android.app.Application
import io.github.slackin.slapster.discovery.LocalNetwork
import io.github.slackin.slapster.login.SavedLogins
import io.github.slackin.slapster.transfer.DownloadQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds what the screens and the download service share. */
class SlapsterApplication : Application() {
    /** For short work that must finish even if the screen that started it closes. */
    val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settings by lazy { Settings(this) }
    val savedLogins by lazy { SavedLogins(this) }
    val network by lazy { LocalNetwork(this) }
    val downloads by lazy { DownloadQueue(this, settings, network) }
}
