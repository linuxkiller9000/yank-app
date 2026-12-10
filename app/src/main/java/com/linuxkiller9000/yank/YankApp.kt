package com.linuxkiller9000.yank

import android.app.Application
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlin.concurrent.thread

class YankApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        thread(name = "yank-backend-init") {
            try {
                YoutubeDL.getInstance().init(this)
                FFmpeg.getInstance().init(this)
                ready = true
                EngineUpdater.runIfDue(this, Prefs(this))
            } catch (t: Throwable) {
                initError = t.message ?: t.toString()
            }
        }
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
