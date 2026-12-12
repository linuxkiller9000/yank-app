package com.linuxkiller9000.yank

import android.content.Context

/**
 * The engine, such as it is: an extractor written in Kotlin that ships inside the
 * app. Starting it is setting up the HTTP downloader NewPipe Extractor uses and
 * handing it the cookies the user signed in with. It is instant, and it cannot
 * fail the way an unpacked interpreter could.
 */
object Runner {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var started = false

    fun init(context: Context) {
        Sources.cookieFor = { url -> Cookies.headerFor(context, url) }
        Sources.appContext = context.applicationContext
        try {
            Sources.init()
            started = true
            failure = null
            YtDlp.attach(context.applicationContext)
            Thread {
                val ok = Aria2.start(context.applicationContext)
                if (!ok) failure = Aria2.lastError() ?: "aria2c would not start"
                // The engine unpacks and proves itself off the main thread, so the first
                // screen is never waiting on Python.
                YtDlp.ensureReady(context.applicationContext)
                YankApp.engineVersion = YtDlp.describe()
                // Files written before the filename fix keep their escaped names, which is
                // what broke the gallery's index for him. The media is fine; only the name
                // changes, and only in our own folders.
                runCatching { Media.repairNames(context.applicationContext) }
            }.apply { name = "yank-engine"; start() }
        } catch (t: Throwable) {
            started = false
            failure = t.message ?: t.javaClass.simpleName
            throw t
        }
    }

    fun available(): Boolean = started && failure == null

    fun lastError(): String? = failure

    fun version(): String = YtDlp.describe()
}
