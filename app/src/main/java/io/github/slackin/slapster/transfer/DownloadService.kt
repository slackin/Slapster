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
 * Runs [DownloadQueue], and keeps the app, processor and Wi-Fi awake while it or
 * [FileJobs] has work to do.
 */
class DownloadService : Service() {
    private val scope = MainScope()
    private val queue by lazy { (application as SlapsterApplication).downloads }
    private val files by lazy { (application as SlapsterApplication).fileJobs }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var downloads: Job? = null
    private var fileJob: Job? = null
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
                merge(queue.items, files.state).conflate().collect {
                    notifications.notify(NOTIFICATION_ID, notification())
                    delay(NOTIFICATION_INTERVAL_MS)
                }
            }
        }
        if (downloads?.isActive != true) {
            downloads = scope.launch {
                queue.run()
                stopUnless(fileJob)
            }
        }
        if (fileJob?.isActive != true) {
            fileJob = scope.launch {
                files.waitUntilDone()
                stopUnless(downloads)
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

    /** Called when one kind of work is done. The [other] kind may still be going on. */
    private fun stopUnless(other: Job?) {
        if (other?.isActive == true) return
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
        val job = files.state.value as? FileJobState.Running
        val items = queue.items.value
        val current = items.firstOrNull { it.status is DownloadStatus.Running }
            ?: items.firstOrNull { it.status.isActive }
        val download = (current?.status as? DownloadStatus.Running)?.progress
        val done = job?.progress?.filesDone ?: download?.filesDone ?: 0
        val total = job?.progress?.filesTotal ?: download?.filesTotal ?: 0
        val fraction = job?.progress?.fraction ?: download?.fraction ?: 0f
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (job == null) R.drawable.ic_download else R.drawable.ic_folder)
            .setContentTitle(
                job?.let { getString(it.job.title) } ?: current?.request?.entry?.name ?: getString(R.string.downloads),
            )
            .setContentText(getString(if (total > 0) R.string.files_of else R.string.preparing, done, total))
            .setProgress(100, (fraction * 100).toInt(), total == 0)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        fun start(context: Context) {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        }
    }
}

val DownloadProgress.fraction: Float
    get() = if (bytesTotal > 0) bytesDone.toFloat() / bytesTotal else 0f
