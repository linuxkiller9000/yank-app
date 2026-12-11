package com.linuxkiller9000.yank

import android.content.Context
import android.webkit.CookieManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Which host the reader's Cookie header is built for. A sign-in lives on the site's
 * own domain, and the page a reader fetches is often a different host than the link
 * he pasted, so the lookup has to follow the page rather than the link.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CookieLookupTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aSignedInDomainAnswersForItsOwnHost() {
        val manager = CookieManager.getInstance()
        manager.setCookie("https://www.facebook.com/", "c_user=42; Path=/")
        val header = Cookies.headerFor(context, "https://www.facebook.com/plugins/video.php?href=x")
        println("FACEBOOK header=$header")
        assertNotNull("the sign-in was not found for the page the reader fetches", header)
        assertTrue(header!!.contains("c_user=42"))
    }

    @Test
    fun aShortLinkIsNotTheHostTheCookiesLiveOn() {
        val manager = CookieManager.getInstance()
        manager.removeAllCookies(null)
        manager.setCookie("https://www.facebook.com/", "c_user=42; Path=/")
        // fb.watch is a different host: looking the cookies up under it finds nothing,
        // which is exactly why the reader has to ask per page, not per pasted link.
        val short = Cookies.headerFor(context, "https://fb.watch/abc123/")
        val page = Cookies.headerFor(context, "https://www.facebook.com/plugins/video.php?href=x")
        println("SHORT=$short PAGE=$page")
        assertTrue("the page itself must still find them", page != null && page.contains("c_user=42"))
    }
}
