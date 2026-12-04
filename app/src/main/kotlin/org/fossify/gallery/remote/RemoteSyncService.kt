package org.fossify.gallery.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the process alive while a remote sync runs. Without a foreground service Android freezes background apps
 * and cuts their network ("Unable to resolve host"), so reading the metadata of tens of thousands of files would
 * crawl or fail. The service itself does no work: RemoteSync runs its thread and reports progress here.
 */
class RemoteSyncService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Remote photo sync", NotificationManager.IMPORTANCE_LOW)
        )
        ServiceCompat.startForeground(this, ID, notification(this, "Starting..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gallery:remote-sync")
            .apply { acquire(WAKE_LOCK_MS) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    /** Android 15 limits data-sync services to ~6 h per day; the sync thread simply carries on as a normal thread. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "remote_sync"
        private const val ID = 4711
        private const val WAKE_LOCK_MS = 6L * 60 * 60 * 1000

        @Volatile
        private var active = false

        private fun notification(context: Context, text: String): Notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Remote photos")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .build()

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, RemoteSyncService::class.java))
                active = true
            } catch (e: Exception) {
                // not allowed right now (app in background): the sync still runs, just without the protection
                RemoteLog.e("service start", e)
            }
        }

        fun stop(context: Context) {
            active = false
            context.stopService(Intent(context, RemoteSyncService::class.java))
        }

        fun progress(context: Context, text: String) {
            if (!active) return
            try {
                context.getSystemService(NotificationManager::class.java).notify(ID, notification(context, text))
            } catch (e: Exception) {
                // progress is cosmetic
            }
        }
    }
}
