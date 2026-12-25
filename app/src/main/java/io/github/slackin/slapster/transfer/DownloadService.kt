package io.github.slackin.slapster.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import io.github.slackin.slapster.MainActivity
import io.github.slackin.slapster.R
import io.github.slackin.slapster.SlapsterApplication
import io.github.slackin.slapster.art.CoverFinder
import io.github.slackin.slapster.art.SearchStatus
import io.github.slackin.slapster.files.FileJobState
import io.github.slackin.slapster.files.FileJobs
import io.github.slackin.slapster.title
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

private const val CHANNEL = "downloads"
private const val NOTIFICATION_ID = 1
private const val LOCK_TAG = "slapster:download"
private const val NOTIFICATION_INTERVAL_MS = 1_000L

/**
 * Runs [DownloadQueue], and keeps the app, processor and Wi-Fi awake while it,
 * [FileJobs] or [CoverFinder] has work to do.
 */
class DownloadService : Service() {
    private val scope = MainScope()
    private val queue by lazy { (application as SlapsterApplication).downloads }
    private val files by lazy { (application as SlapsterApplication).fileJobs }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val covers by lazy { (application as SlapsterApplication).coverFinder }

    /** Each kind of work, by how to wait for its end. */
    private val kinds by lazy { listOf<suspend () -> Unit>(queue::run, files::waitUntilDone, covers::waitUntilDone) }
    private val running = mutableMapOf<Int, Job>()
    private var updates: Job? = null
    private var lastStartId = 0

    private val processorLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, LOCK_TAG)
    }

    @Suppress("DEPRECATION") // The newer Wi-Fi mode only works while the screen is on.
    private val wifiLock by lazy {
        getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, LOCK_TAG)
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW),
        )
        val notification = notification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: IllegalStateException) {
            // Android restarted this in the background but doesn't let it run there.
            // The downloads continue when the app is opened.
            stopSelf()
            return START_NOT_STICKY
        }
        stayAwake(true)
        if (updates?.isActive != true) {
            updates = scope.launch {
                merge(queue.items, files.state, covers.state).conflate().collect {
                    notifications.notify(NOTIFICATION_ID, notification())
                    delay(NOTIFICATION_INTERVAL_MS)
                }
            }
        }
        kinds.forEachIndexed { kind, waitUntilDone ->
            if (running[kind]?.isActive == true) return@forEachIndexed
            running[kind] = scope.launch {
                waitUntilDone()
                running -= kind
                stopIfDone()
            }
        }
        return START_STICKY
    }

    /** Android 15 and later limit how long downloads may run in the background. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        stayAwake(false)
        queue.stopped()
    }

    private fun stopIfDone() {
        if (running.isNotEmpty()) return
        updates?.cancel()
        stayAwake(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Does nothing if more work was added in the meantime.
        stopSelf(lastStartId)
    }

    private fun stayAwake(isAwake: Boolean) {
        if (isAwake == processorLock.isHeld) return
        if (isAwake) {
            processorLock.acquire()
            wifiLock.acquire()
        } else {
            wifiLock.release()
            processorLock.release()
        }
    }

    private fun notification(): Notification {
        val work = fileWork() ?: downloadWork() ?: coverWork()
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(work?.icon ?: R.drawable.ic_download)
            .setContentTitle(work?.title ?: getString(R.string.downloads))
            .setContentText(work?.details ?: getString(R.string.preparing))
            .setProgress(100, ((work?.fraction ?: 0f) * 100).toInt(), work?.details == null)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    /** What the notification says. [details] is null until it's known how much there is to do. */
    private class Work(val icon: Int, val title: String, val details: String?, val fraction: Float)

    private fun fileWork(): Work? = (files.state.value as? FileJobState.Running)?.let {
        Work(R.drawable.ic_folder, getString(it.job.title), files(it.progress.filesDone, it.progress.filesTotal), it.progress.fraction)
    }

    private fun downloadWork(): Work? {
        val items = queue.items.value
        val item = items.firstOrNull { it.status is DownloadStatus.Running } ?: items.firstOrNull { it.status.isActive }
        val progress = (item?.status as? DownloadStatus.Running)?.progress
        return item?.let {
            val details = progress?.let { files(it.filesDone, it.filesTotal) }
            Work(R.drawable.ic_download, it.request.entry.name, details, progress?.fraction ?: 0f)
        }
    }

    private fun coverWork(): Work? = covers.state.value?.takeIf { it.status == SearchStatus.RUNNING }?.let {
        val fraction = if (it.albums > 0) it.albumsChecked.toFloat() / it.albums else 0f
        val details = getString(R.string.albums_checked, it.albumsChecked, it.albums)
        Work(R.drawable.ic_music, getString(R.string.finding_covers), details, fraction)
    }

    private fun files(done: Int, total: Int): String? =
        if (total > 0) getString(R.string.files_of, done, total) else null

    companion object {
        fun start(context: Context) {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        }
    }
}

val DownloadProgress.fraction: Float
    get() = if (bytesTotal > 0) bytesDone.toFloat() / bytesTotal else 0f
