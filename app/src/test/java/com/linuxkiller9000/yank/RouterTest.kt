package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The router picks one path per link and says why; no network is needed for that. */
@RunWith(RobolectricTestRunner::class)
class RouterTest {

    private fun route(url: String) = Router.route(url).also {
        println("ROUTE $url -> ${it.path} site=${it.site} transfer=${it.transfer} :: ${it.reason}")
    }

    @Test
    fun youTubeGoesThroughTheExtractorAndAria2() {
        for (url in listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ"
        )) {
            val r = route(url)
            assertEquals(Router.Path.YOUTUBE, r.path)
            assertEquals("aria2", r.transfer)
            assertTrue(r.reason.isNotBlank())
        }
    }

    @Test
    fun soundCloudGoesThroughItsPiecesNotAria2() {
        val r = route("https://soundcloud.com/rick-astley-official/never-gonna-give-you-up")
        assertEquals(Router.Path.SOUNDCLOUD, r.path)
        assertEquals("built-in", r.transfer)
    }

    @Test
    fun spotifyIsACatalogueLookup() {
        val r = route("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT")
        assertEquals(Router.Path.SPOTIFY_LOOKUP, r.path)
        assertTrue("reason should say where it looks: ${r.reason}", r.reason.contains("SoundCloud"))
    }

    @Test
    fun theSitesWithOurOwnReadersAreNamed() {
        val cases = mapOf(
            "https://www.tiktok.com/@user/video/123" to "TikTok",
            "https://x.com/user/status/123" to "X",
            "https://www.instagram.com/p/abc123/" to "Instagram",
            "https://www.facebook.com/watch/?v=123" to "Facebook"
        )
        for ((url, name) in cases) {
            val r = route(url)
            assertEquals("wrong path for $url", Router.Path.OWN_READER, r.path)
            assertEquals("wrong site name for $url", name, r.site)
            assertTrue("reason should name the site: ${r.reason}", r.reason.startsWith("$name:"))
        }
    }

    @Test
    fun aSiteNoNativeReaderKnowsGoesToTheEngine() {
        YtDlp.setStateForTest(YtDlp.State.Ready("2025.11.12"))
        val r = route("https://example.com/some/video")
        assertEquals(Router.Path.YTDLP, r.path)
        assertTrue("reason should name the host: ${r.reason}", r.reason.contains("example.com"))
        assertTrue("reason should say who reads it: ${r.reason}", r.reason.contains("yt-dlp"))
        assertEquals("aria2", r.transfer)
    }

    @Test
    fun withTheEngineBrokenAnUnreadableSiteSaysWhy() {
        YtDlp.setStateForTest(YtDlp.State.Broken("python would not start"))
        val r = route("https://example.com/some/video")
        assertEquals(Router.Path.UNSUPPORTED, r.path)
        assertTrue("reason should name the host: ${r.reason}", r.reason.contains("example.com"))
        // The engine's own probe runs at launch in this JVM too, so the detail is
        // whatever it reported; what matters is that the row carries it.
        assertTrue("reason should carry the engine failure: ${r.reason}", r.reason.contains("yt-dlp did not start"))
        assertEquals("none", r.transfer)
        YtDlp.setStateForTest(YtDlp.State.NotReady)
    }

    @Test
    fun rubbishIsNotALink() {
        assertEquals(Router.Path.UNSUPPORTED, route("not a link at all").path)
    }
}
