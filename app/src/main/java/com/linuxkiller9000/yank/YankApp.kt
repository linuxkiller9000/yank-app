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
        ready = Runner.available()
        if (!ready) initError = "The media engine files are missing."
    }

    companion object {
        lateinit var instance: YankApp
            private set

        @Volatile
        var ready: Boolean = false

        @Volatile
        var initError: String? = null
    }
}
