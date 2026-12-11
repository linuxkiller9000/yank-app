package com.linuxkiller9000.yank

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

/**
 * There is no separate engine to update any more. The extractor is Kotlin that
 * ships in the APK, so it moves forward with the app, through the same updater
 * that delivers everything else. This keeps the settings row honest instead of
 * offering a "check for engine updates" button that has nothing to check.
 */
object EngineUpdater {

    enum class Phase { IDLE, CHECKING, UPDATING, UPDATED, CURRENT, FAILED }

    data class State(val phase: Phase, val text: String = "", val from: String = "", val to: String = "")

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var state = State(Phase.IDLE)

    fun version(context: Context): String = Runner.version()

    fun runIfDue(context: Context, prefs: Prefs) {
        val sixHours = 6 * 60 * 60 * 1000L
        if (System.currentTimeMillis() - prefs.lastEngineCheck < sixHours) return
        run(context, prefs)
    }

    fun run(context: Context, prefs: Prefs) {
        prefs.lastEngineCheck = System.currentTimeMillis()
        publish(State(Phase.CHECKING, "Starting the engine…"))
        when (val state = YtDlp.ensureReady(context)) {
            is YtDlp.State.Ready -> publish(
                State(Phase.CURRENT, "yt-dlp ${state.version} is ready. It reads the sites the built-in readers do not.", state.version, state.version)
            )
            is YtDlp.State.Broken -> publish(
                State(Phase.FAILED, "yt-dlp did not start: ${state.detail}")
            )
            YtDlp.State.NotReady -> publish(State(Phase.IDLE, "The engine is starting."))
        }
    }

    /**
     * Pulls a newer yt-dlp payload, the only part of the engine that can move on its
     * own. The Python runtime ships in the APK and only changes with the app.
     */
    fun update(context: Context, prefs: Prefs) {
        prefs.lastEngineCheck = System.currentTimeMillis()
        publish(State(Phase.UPDATING, "Updating yt-dlp…"))
        Thread {
            val result = runCatching {
                com.yausername.youtubedl_android.YoutubeDL.updateYoutubeDL(
                    context.applicationContext,
                    com.yausername.youtubedl_android.YoutubeDL.UpdateChannel.STABLE
                )
            }
            val after = runCatching {
                com.yausername.youtubedl_android.YoutubeDL.version(context.applicationContext)
            }.getOrNull().orEmpty()
            result.fold(
                onSuccess = { status ->
                    publish(
                        State(
                            Phase.UPDATED,
                            when (status?.name) {
                                "ALREADY_UP_TO_DATE" -> "yt-dlp is already up to date" + if (after.isNotBlank()) " ($after)." else "."
                                "DONE" -> "yt-dlp updated" + if (after.isNotBlank()) " to $after." else "."
                                else -> "yt-dlp: ${status?.name?.lowercase()?.replace('_', ' ') ?: "no result"}."
                            },
                            after,
                            after
                        )
                    )
                },
                onFailure = { t ->
                    publish(State(Phase.FAILED, "The engine update failed: " + (t.message ?: "no reason given").take(160)))
                }
            )
        }.apply { name = "yank-engine-update"; start() }
    }

    private fun publish(next: State) {
        state = next
        listeners.forEach { runCatching { it() } }
    }
}
