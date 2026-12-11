package com.linuxkiller9000.yank

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The Spotify path, run against the real oEmbed endpoint and real search results. */
@RunWith(RobolectricTestRunner::class)
class SpotifyTest {

    private fun online(): Boolean = runCatching {
        Net.get("https://open.spotify.com/oembed?url=https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT", emptyMap(), 8000).code in 200..299
    }.getOrDefault(false)

    @Test
    fun trackAndArtistComeFromTheLink() {
        assumeTrue("no network here", online())
        val track = Links.spotifyTrack("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc123")
        println("SPOTIFY track=$track")
        assertTrue("no track read from the link", track != null && track.second.isNotBlank())
    }

    /** YouTube Music is reached through the YouTube service with a music filter. */
    @Test
    fun youTubeMusicSearchIsWiredUp() {
        Sources.init()
        val service = org.schabi.newpipe.extractor.NewPipe.getService(0)
        val handler = service.searchQHFactory.fromQuery(
            "Rick Astley Never Gonna Give You Up",
            listOf(org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
            ""
        )
        println("YTM filters=${handler.contentFilters} url=${handler.url}")
        assertTrue("no music filter on the handler", handler.contentFilters.first().startsWith("music_"))
        assertTrue("handler url is not a music search", handler.url.contains("music.youtube.com"))
        val extractor = service.getSearchExtractor(handler)
        assertTrue(
            "YouTube service did not pick the music extractor: ${extractor.javaClass.name}",
            extractor is org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeMusicSearchExtractor
        )
    }

    @Test
    fun musicLinksBecomePlainWatchLinks() {
        assertTrue(
            Sources.watchUrl("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVM") ==
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )
        assertTrue(Sources.watchUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ") == "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertTrue(Sources.watchUrl("https://soundcloud.com/x/y") == null)
    }

    @Test
    fun aRealTrackFindsADownloadableMatch() {
        assumeTrue("no network here", online())
        val (artist, title) = Links.spotifyTrack("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT")!!
        val lookup = Sources.findTrack(artist, title)
        val match = lookup.match
        println("SPOTIFY services=" + Sources.serviceNames())
        println("SPOTIFY artist=$artist title=$title match=${match?.site} '${match?.title}' score=${match?.score}")
        println("SPOTIFY url=${match?.url}")
        println("SPOTIFY trace=" + lookup.trace)
        assertTrue("no match found for $artist - $title", match != null)
        assertTrue("match scored too low: ${match?.score}", (match?.score ?: 0.0) >= 0.4)
    }
}
