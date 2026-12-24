package com.youtubelite.app.download

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.youtubelite.app.R
import com.youtubelite.app.YoutubeLiteApp
import com.youtubelite.app.ui.MainActivity
import com.youtubelite.app.ui.OpenFolderActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the queue moving with the screen off or the app closed, and shows the progress. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine by lazy { YoutubeLiteApp.from(this).downloads }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var watching: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(
                this, ID_PROGRESS, progressNotification(engine.progress.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } catch (e: IllegalStateException) { // Android 12+: started by the system without the app in front
            stopSelf(startId)
            return START_NOT_STICKY
        }
        notifications.cancel(ID_DONE)
        when (intent?.action) {
            ACTION_CANCEL -> engine.cancelAll(keepPartial = true)
            null -> engine.start() // the system recreated the service after ending the app
        }
        watching?.cancel()
        watching = scope.launch {
            engine.progress.collect { p ->
                keepAwake(p.running)
                if (p.active) notifications.notify(ID_PROGRESS, progressNotification(p)) else finish(p, startId)
            }
        }
        return START_STICKY
    }

    /** Android 15+: the system limits the daily time of this kind of service. */
    override fun onTimeout(startId: Int, fgsType: Int) = engine.cancelAll(keepPartial = true)

    private fun finish(p: DownloadProgress, startId: Int) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (p.message.isNotBlank()) notifications.notify(ID_DONE, doneNotification(p))
        stopSelf(startId)
    }

    private fun keepAwake(on: Boolean) {
        val held = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MusicLite:download")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        if (on) held.acquire(WAKE_LIMIT_MS) else if (held.isHeld) held.release()
    }

    private fun progressNotification(p: DownloadProgress): Notification = base()
        .setSmallIcon(R.drawable.ic_download)
        .setContentTitle(getString(R.string.downloading_title))
        .setContentText(p.message)
        .setProgress(100, p.percent, p.active && !p.running)
        .setOngoing(true)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .addAction(0, getString(R.string.open_folder), openFolder())
        .addAction(0, getString(R.string.cancel_download_btn), command(ACTION_CANCEL))
        .build()

    private fun doneNotification(p: DownloadProgress): Notification = base()
        .setSmallIcon(R.drawable.ic_download)
        .setContentTitle(
            getString(if (p.unfinishedCount > 0) R.string.download_incomplete else R.string.download_complete)
        )
        .setContentText(p.message)
        .setAutoCancel(true)
        .addAction(0, getString(R.string.open_folder), openFolder())
        .build()

    private fun base(): NotificationCompat.Builder {
        if (notifications.getNotificationChannel(CHANNEL) == null) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openApp = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PENDING_FLAGS
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentIntent(openApp)
            .setOnlyAlertOnce(true)
            .setSilent(true)
    }

    private fun openFolder() =
        PendingIntent.getActivity(this, 2, Intent(this, OpenFolderActivity::class.java), PENDING_FLAGS)

    private fun command(action: String) = PendingIntent.getService(
        this, 3, Intent(this, DownloadService::class.java).setAction(action), PENDING_FLAGS
    )

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID_PROGRESS = 7201
        private const val ID_DONE = 7202
        private const val WAKE_LIMIT_MS = 10 * 60 * 1000L
        private const val ACTION_CANCEL = "com.youtubelite.app.CANCEL_DOWNLOADS"
        private const val ACTION_RUN = "com.youtubelite.app.RUN_DOWNLOADS"
        private const val PENDING_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        /** If Android refuses (app in the background), the queue moves while the app is alive. */
        fun run(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, DownloadService::class.java).setAction(ACTION_RUN)
                )
            } catch (e: IllegalStateException) {
                if (Build.VERSION.SDK_INT >= 31 && e !is ForegroundServiceStartNotAllowedException) throw e
            }
        }
    }
}
