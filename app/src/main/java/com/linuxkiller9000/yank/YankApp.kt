package com.linuxkiller9000.yank

import android.app.Application

class YankApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        // The engine library owns its own bootstrap; all we do is start it and
        // report honestly whether it came up.
        Thread {
            try {
                Runner.init(this)
                engineVersion = Runner.version()
                ready = true
            } catch (t: Throwable) {
                initError = Runner.lastError() ?: (t.message ?: "unknown error")
            }
        }.start()
    }

    companion object {
        lateinit var instance: YankApp
            private set

        @Volatile
        var ready: Boolean = false

        @Volatile
        var initError: String? = null

        /** What the engine reported about itself, e.g. the yt-dlp version. */
        @Volatile
        var engineVersion: String = ""
    }
}
