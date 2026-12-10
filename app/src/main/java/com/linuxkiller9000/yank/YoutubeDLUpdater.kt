package com.linuxkiller9000.yank

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import java.util.concurrent.CopyOnWriteArrayList

/**
 * yt-dlp goes stale within weeks and YouTube stops working. So the engine is
 * checked on launch and updated without being asked, and the row always says
 * what happened and which version it moved from and to. Nothing is silent.
 */
object EngineUpdater {

    enum class Phase { IDLE, CHECKING, UPDATING, UPDATED, CURRENT, FAILED }

    data class State(val phase: Phase, val text: String = "", val from: String = "", val to: String = "")

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var state = State(Phase.IDLE)

    @Volatile
    private var running = false

    /** The yt-dlp version the app is actually running, or "" if it cannot be read yet. */
    fun version(context: Context): String =
        runCatching { YoutubeDL.getInstance().version(context) }.getOrNull().orEmpty()

    /** Launch check. Skips if a check already happened in the last six hours. */
    fun runIfDue(context: Context, prefs: Prefs) {
        val sixHours = 6 * 60 * 60 * 1000L
        if (System.currentTimeMillis() - prefs.lastEngineCheck < sixHours) return
        run(context, prefs)
    }

    fun run(context: Context, prefs: Prefs) {
        if (running) return
        running = true
        prefs.lastEngineCheck = System.currentTimeMillis()
        val from = version(context)
        publish(State(Phase.CHECKING, "Checking the download engine…", from))
        Thread {
            val attempt = runCatching {
                YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
            }
            val to = version(context).ifBlank { from }
            val next = attempt.fold(
                onSuccess = { status ->
                    if (status == YoutubeDL.UpdateStatus.DONE && to != from && from.isNotBlank()) {
                        State(Phase.UPDATED, "Download engine updated: $from → $to", from, to)
                    } else if (status == YoutubeDL.UpdateStatus.DONE) {
                        State(Phase.UPDATED, "Download engine updated. Now on $to", from, to)
                    } else {
                        State(Phase.CURRENT, "Download engine is current ($to)", from, to)
                    }
                },
                onFailure = { t ->
                    State(
                        Phase.FAILED,
                        "Engine update failed: ${t.message ?: "unknown error"}. Tap to retry.",
                        from
                    )
                }
            )
            running = false
            publish(next)
        }.start()
    }

    private fun publish(next: State) {
        state = next
        listeners.forEach { runCatching { it() } }
    }
}
