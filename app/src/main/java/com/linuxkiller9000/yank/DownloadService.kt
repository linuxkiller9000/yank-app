package com.linuxkiller9000.yank

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class DownloadService : Service() {

    private var lastUpdate = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        Engine.onFinished = { stopSelf() }
        EngineBus.listeners.add(::refreshNotification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            Engine.cancel()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        Engine.start(this)
        if (!Engine.isBusy() && !Engine.hasQueued()) stopSelf()
        // If Android kills the service it comes back and picks the queue up again, rather
        // than dropping a half-downloaded file on the floor. It stops when he stops it.
        return START_STICKY
    }

    override fun onDestroy() {
        EngineBus.listeners.remove(::refreshNotification)
        Engine.onFinished = null
        super.onDestroy()
    }

    private fun refreshNotification() {
        val now = System.currentTimeMillis()
        if (now - lastUpdate < 700) return
        lastUpdate = now
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val queue = Engine.snapshot()
        val working = queue.firstOrNull { it.status == Engine.Status.WORKING }
        val workingCount = queue.count { it.status == Engine.Status.WORKING }
        val done = queue.count { it.status == Engine.Status.SAVED }
        val total = queue.size
        val title = when {
            workingCount > 1 -> "$workingCount downloads at once"
            else -> working?.title?.ifBlank { "Downloading" } ?: "Yank"
        }
        val text = when {
            working != null -> "${working.detail} · $done of $total done"
            done > 0 -> "$done saved"
            else -> "Finishing up"
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, working?.progress ?: 0, working == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.cancel_download), cancel)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "yank-downloads"
        const val NOTIFICATION_ID = 4211
        const val ACTION_CANCEL = "com.linuxkiller9000.yank.CANCEL"

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
