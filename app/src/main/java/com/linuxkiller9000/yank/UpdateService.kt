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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The updater's visible state, shared between the download service and the screen
 * so nothing about an update is silent: checking, found, downloading with real
 * bytes, verifying, ready, failed with a reason.
 */
object UpdateBus {

    enum class State { IDLE, CHECKING, FOUND, DOWNLOADING, VERIFYING, READY, INSTALLING, FAILED }

    @Volatile var state: State = State.IDLE
    @Volatile var release: UpdateChecker.Release? = null
    @Volatile var message: String = ""
    @Volatile var progress: Int = 0
    @Volatile var bytes: Long = 0L
    @Volatile var total: Long = 0L
    @Volatile var file: File? = null

    /**
     * Set when a patch was tried and did not work. The next attempt downloads the
     * full app instead, and only after the user asked for it: a silent 60 MB
     * download on a phone with limited data is worse than a failed update.
     */
    @Volatile var fullDownloadOnly: Boolean = false

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun publish(
        newState: State,
        newMessage: String = message,
        newProgress: Int = progress,
        newBytes: Long = bytes,
        newTotal: Long = total
    ) {
        state = newState
        message = newMessage
        progress = newProgress
        bytes = newBytes
        total = newTotal
        listeners.forEach { runCatching { it() } }
    }

    fun reset() {
        state = State.IDLE
        message = ""
        progress = 0
        bytes = 0
        total = 0
        file = null
        fullDownloadOnly = false
        listeners.forEach { runCatching { it() } }
    }
}

/** Downloads an update in a foreground service, so backgrounding the app does not kill it. */
class UpdateService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val release = UpdateBus.release
        if (release == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification(0))
        Thread {
            // A published patch for exactly this build is tried first; the full APK is
            // always the fallback, and whichever path ran is named on the screen.
            val from = UpdateChecker.currentVersion(this)
            val patchUrl = if (UpdateBus.fullDownloadOnly) null else DeltaUpdate.patchUrl(release, from)
            var deltaNote: String? = null
            if (patchUrl != null) {
                UpdateBus.publish(
                    UpdateBus.State.DOWNLOADING,
                    "Downloading a ${from} to ${release.version} patch",
                    0, 0, 0
                )
                val outcome = DeltaUpdate.attempt(this, release, patchUrl) { done, total ->
                    val percent = if (total > 0) ((done * 100) / total).toInt() else 0
                    UpdateBus.publish(
                        UpdateBus.State.DOWNLOADING,
                        "Downloading a ${from} to ${release.version} patch",
                        percent, done, total
                    )
                    notify(percent, done, total, release.version)
                }
                val rebuilt = outcome.file
                if (rebuilt != null) {
                    UpdateBus.file = rebuilt
                    UpdateBus.publish(
                        UpdateBus.State.READY,
                        outcome.note + " Android asks once.",
                        100, rebuilt.length(), rebuilt.length()
                    )
                    stopSelf()
                    return@Thread
                }
                // The patch is the cheap path, but it is not the only one. Stop here
                // and let him decide, rather than spending his data on a fallback.
                deltaNote = outcome.note
                UpdateBus.fullDownloadOnly = true
                UpdateBus.publish(
                    UpdateBus.State.FAILED,
                    "${outcome.note} Tap Retry to download the full app instead (${Media.humanSize(release.sizeBytes)}).",
                    0, 0, 0
                )
                stopSelf()
                return@Thread
            }
            val target = UpdateChecker.download(this, release) { done, total ->
                val percent = if (total > 0) ((done * 100) / total).toInt() else 0
                UpdateBus.publish(
                    UpdateBus.State.DOWNLOADING,
                    "Downloading ${release.version}",
                    percent,
                    done,
                    total
                )
                notify(percent, done, total, release.version)
            }
            if (target == null) {
                clearPartials()
                UpdateBus.publish(UpdateBus.State.FAILED, "The download failed. Tap retry.", 0, 0, 0)
                stopSelf()
                return@Thread
            }
            UpdateBus.publish(UpdateBus.State.VERIFYING, "Checking the file…", 100, target.length(), target.length())
            val problem = UpdateChecker.verify(this, target, release)
            if (problem != null) {
                target.delete()
                clearPartials()
                UpdateBus.publish(UpdateBus.State.FAILED, problem, 0, 0, 0)
                stopSelf()
                return@Thread
            }
            UpdateBus.file = target
            val readyNote = if (deltaNote != null) {
                "Ready to install (the patch was not used: $deltaNote). Android asks once."
            } else {
                "Ready to install. Android asks once."
            }
            UpdateBus.publish(
                UpdateBus.State.READY,
                readyNote,
                100,
                target.length(),
                target.length()
            )
            stopSelf()
        }.start()
        return START_NOT_STICKY
    }

    private fun clearPartials() {
        runCatching { File(cacheDir, "updates").listFiles()?.forEach { it.delete() } }
    }

    private fun notify(percent: Int, done: Long, total: Long, version: String) {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(percent, done, total, version))
        }
    }

    private fun buildNotification(
        percent: Int,
        done: Long = 0,
        total: Long = 0,
        version: String = ""
    ): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = if (total > 0) {
            "Yank $version · ${Media.humanSize(done)} of ${Media.humanSize(total)} · $percent%"
        } else {
            "Yank $version"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_refresh)
            .setContentTitle("Updating Yank")
            .setContentText(text)
            .setProgress(100, percent, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "Updates", NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(false)
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "yank-updates"
        const val NOTIFICATION_ID = 4212

        fun start(context: Context, release: UpdateChecker.Release) {
            UpdateBus.release = release
            UpdateBus.publish(UpdateBus.State.DOWNLOADING, "Starting the download…", 0, 0, release.sizeBytes)
            val intent = Intent(context, UpdateService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
