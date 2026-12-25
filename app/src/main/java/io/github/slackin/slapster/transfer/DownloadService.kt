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
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val CHANNEL = "downloads"
private const val NOTIFICATION_ID = 1
private const val LOCK_TAG = "slapster:download"
private const val NOTIFICATION_INTERVAL_MS = 1_000L

/** Keeps the app, processor and Wi-Fi awake while [DownloadQueue] has work to do. */
class DownloadService : Service() {
    private val scope = MainScope()
    private val queue by lazy { (application as SlapsterApplication).downloads }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var worker: Job? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW),
        )
        val notification = notification(queue.items.value)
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
        if (worker?.isActive != true) worker = scope.launch { work() }
        return START_STICKY
    }

    /** Android 15 and later limit how long downloads may run in the background. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        queue.stopped()
    }

    private suspend fun work() {
        withDeviceAwake {
            coroutineScope {
                val updates = launch {
                    queue.items.collect {
                        notifications.notify(NOTIFICATION_ID, notification(it))
                        delay(NOTIFICATION_INTERVAL_MS)
                    }
                }
                queue.run()
                updates.cancel()
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Does nothing if another download was added in the meantime.
        stopSelf(lastStartId)
    }

    @Suppress("DEPRECATION") // The newer Wi-Fi mode only works while the screen is on.
    private suspend fun withDeviceAwake(action: suspend () -> Unit) {
        val processor = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, LOCK_TAG)
        val wifi = getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, LOCK_TAG)
        processor.acquire()
        wifi.acquire()
        try {
            action()
        } finally {
            wifi.release()
            processor.release()
        }
    }

    private fun notification(items: List<DownloadItem>): Notification {
        val current = items.firstOrNull { it.status is DownloadStatus.Running }
            ?: items.firstOrNull { it.status.isActive }
        val progress = (current?.status as? DownloadStatus.Running)?.progress
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(current?.request?.entry?.name ?: getString(R.string.downloads))
            .setContentText(
                progress?.let { getString(R.string.files_of, it.filesDone, it.filesTotal) }
                    ?: getString(R.string.preparing),
            )
            .setProgress(100, progress?.percent ?: 0, progress == null)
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

val DownloadProgress.percent: Int get() = (fraction * 100).toInt()
