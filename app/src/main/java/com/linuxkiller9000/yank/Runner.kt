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
        try {
            Sources.init()
            started = true
            failure = null
            Thread {
                val ok = Aria2.start(context.applicationContext)
                if (!ok) failure = Aria2.lastError() ?: "aria2c would not start"
            }.apply { name = "yank-aria2"; start() }
        } catch (t: Throwable) {
            started = false
            failure = t.message ?: t.javaClass.simpleName
            throw t
        }
    }

    fun available(): Boolean = started && failure == null

    fun lastError(): String? = failure

    fun version(): String = "Kotlin extractor, built in"
}
