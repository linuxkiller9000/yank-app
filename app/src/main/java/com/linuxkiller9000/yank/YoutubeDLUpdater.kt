package com.linuxkiller9000.yank

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList

/**
 * yt-dlp goes stale within weeks and YouTube stops working. It now lives in the
 * engine folder rather than inside the APK, so updating it is a three megabyte
 * download in place, not an app install. The version it moved from and to is
 * always shown.
 */
object EngineUpdater {

    private const val YTDLP_URL = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp"

    enum class Phase { IDLE, CHECKING, UPDATING, UPDATED, CURRENT, FAILED }

    data class State(val phase: Phase, val text: String = "", val from: String = "", val to: String = "")

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var state = State(Phase.IDLE)

    @Volatile
    private var running = false

    fun version(context: Context): String = if (Runner.available()) Runner.version() else ""

    fun runIfDue(context: Context, prefs: Prefs) {
        val sixHours = 6 * 60 * 60 * 1000L
        if (System.currentTimeMillis() - prefs.lastEngineCheck < sixHours) return
        run(context, prefs)
    }

    fun run(context: Context, prefs: Prefs) {
        if (running) return
        if (!EnginePack.isReady(context)) {
            publish(State(Phase.FAILED, "The media engine is still downloading. Try again in a moment."))
            return
        }
        running = true
        prefs.lastEngineCheck = System.currentTimeMillis()
        val from = version(context)
        publish(State(Phase.CHECKING, "Checking the download engine…", from))
        Thread {
            val next = try {
                publish(State(Phase.UPDATING, "Downloading the latest yt-dlp…", from))
                val target = File(EnginePack.root(context), "yt-dlp")
                val fresh = File(EnginePack.root(context), "yt-dlp.new")
                fetch(YTDLP_URL, fresh)
                if (!fresh.isFile || fresh.length() < 1_000_000L) {
                    fresh.delete()
                    State(Phase.FAILED, "The yt-dlp download was empty. Tap to retry.", from)
                } else {
                    fresh.setExecutable(true)
                    val backup = File(EnginePack.root(context), "yt-dlp.old")
                    runCatching { backup.delete() }
                    runCatching { target.renameTo(backup) }
                    if (!fresh.renameTo(target)) {
                        runCatching { backup.renameTo(target) }
                        State(Phase.FAILED, "yt-dlp could not be replaced. Tap to retry.", from)
                    } else {
                        // A downloaded yt-dlp is only good if the engine still starts
                        // with it. If it does not, put the previous one back and say
                        // exactly why, rather than leaving downloads broken silently.
                        val check = Runner.selfCheck()
                        if (!check.first) {
                            runCatching { target.delete() }
                            if (backup.isFile) runCatching { backup.renameTo(target) }
                            State(Phase.FAILED, "${check.second} The previous engine was put back.", from, from)
                        } else {
                            runCatching { backup.delete() }
                            val to = check.second.ifBlank { from }
                            if (to.isNotBlank() && to != from) {
                                State(Phase.UPDATED, "Download engine updated: $from → $to", from, to)
                            } else {
                                State(Phase.CURRENT, "Download engine is current (${to.ifBlank { from }})", from, to)
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                State(Phase.FAILED, "Engine update failed: ${t.message ?: "unknown error"}. Tap to retry.", from)
            }
            running = false
            publish(next)
        }.start()
    }

    private fun fetch(url: String, target: File) {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 60000
                instanceFollowRedirects = true
            }
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("the server answered ${connection.responseCode}")
            }
            connection.inputStream.use { input ->
                target.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
            }
        } finally {
            connection?.disconnect()
        }
    }

    private fun publish(next: State) {
        state = next
        listeners.forEach { runCatching { it() } }
    }
}
