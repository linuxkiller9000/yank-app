package com.linuxkiller9000.yank

import android.app.Application

class YankApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        EnginePack.listeners.add {
            if (EnginePack.state.phase == EnginePack.Phase.READY) markReady()
        }
        if (EnginePack.isReady(this)) {
            markReady()
        } else {
            // Usable straight away: the queue says the engine is arriving, and
            // nothing hangs waiting for it.
            EnginePack.ensure(this)
        }
    }

    private fun markReady() {
        if (ready) return
        Runner.configure(this, EnginePack.root(this))
        if (!Runner.available()) {
            initError = "The media engine files are missing."
            return
        }
        // The pack is on disk; now prove the interpreter it holds can actually
        // start. A file count says nothing about that.
        Thread {
            val (ok, detail) = Runner.selfCheck()
            if (ok) {
                engineVersion = detail
                ready = true
            } else {
                initError = detail
                EnginePack.reportFailure(this, detail)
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
