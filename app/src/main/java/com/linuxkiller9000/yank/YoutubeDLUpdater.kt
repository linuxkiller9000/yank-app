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
        val current = version(context)
        publish(
            State(
                Phase.CURRENT,
                "The extractor is built in ($current). It updates with the app, not on its own.",
                current,
                current
            )
        )
    }

    private fun publish(next: State) {
        state = next
        listeners.forEach { runCatching { it() } }
    }
}
