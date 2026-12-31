package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The embed pages exactly as Instagram served them on Dec 31 2026, saved beside the test
 * so the parse is checked against the real document and not only against a sample.
 *
 * Three reels and one carousel: the reel he reported on Dec 28, and three public posts
 * from other accounts. If the parse only worked for the one link in his log it would be
 * a coincidence, not a fix.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class InstagramLivePageTest {

    private fun page(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("instagram/$name.html")!!
            .bufferedReader().use { it.readText() }

    private val reels = mapOf(
        "reel-reported" to "DhbvqDLRok-",
        "reel-nasa" to "DfhyUf-vhkA",
        "reel-sphere" to "DhUFHRIBttP"
    )

    @Test
    fun everyRealReelPageGivesAVideoUrlAndTheUrlIsClean() {
        for ((file, code) in reels) {
            val body = page(file)
            assertTrue("$file is not recognised as carrying the post", Own.instagramHasPost(body, code))
            val link = Own.instagramMediaUrl(body, code)
            assertNotNull("$file gave no video url", link)
            println("LIVE $file -> $link")
            assertTrue("$file did not give an http url: $link", link!!.startsWith("https://"))
            assertFalse("$file left an escape in the url: $link", link.contains("\\"))
            assertTrue("$file gave a url that is not a file: $link", link.contains(".mp4") || link.contains("/o1/v/"))
            assertEquals("$file's shortcode is not the one in the page", code, Own.instagramContextPost(body)?.optString("shortcode"))
        }
    }

    @Test
    fun aRealCarouselPageIsAPictureAndNotAVideo() {
        val body = page("carousel")
        val code = "DgqSvVqn29N"
        assertNull("a carousel has no video url of its own", Own.instagramMediaUrl(body, code))
        val picture = Own.instagramEmbedStill(body)
        println("LIVE carousel -> $picture")
        assertNotNull("the carousel gave no picture", picture)
        assertTrue(picture!!.startsWith("https://"))
    }
}
