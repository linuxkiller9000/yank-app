package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * yt-dlp's own JSON turned into the app's streams. The fixture is a real dump taken
 * from the engine this build ships (a public SoundCloud track), so the shape and the
 * field names are the ones the app will actually see.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class YtDlpParseTest {

    private fun fixture(): String =
        javaClass.classLoader!!.getResourceAsStream("ytdlp-soundcloud.json")!!
            .bufferedReader().use { it.readText() }

    @Test
    fun aRealDumpBecomesStreams() {
        val info = YtDlp.mediaInfoFrom(fixture())
        assertEquals("Flickermood", info.title)
        assertTrue("duration should be read", info.durationSec > 200)
        assertTrue("no streams at all", info.streams.isNotEmpty())
        assertTrue("no audio", info.audio().isNotEmpty())
        val audio = info.audio().maxByOrNull { it.bitrateKbps }!!
        assertEquals("m4a", audio.ext)
        assertTrue("size should come from the dump", (audio.sizeBytes ?: 0L) > 0L)
        assertTrue("a playlist stream must be marked as one", audio.hls)
    }

    @Test
    fun splitVideoAndAudioFormatsAreNotOffered() {
        val dump = """
            {"title":"Split","duration":60,"formats":[
              {"protocol":"https","url":"https://cdn/video.mp4","vcodec":"avc1.4d401f","acodec":"none","ext":"mp4","height":1080,"tbr":2500,"filesize":1000},
              {"protocol":"https","url":"https://cdn/audio.m4a","vcodec":"none","acodec":"mp4a.40.2","ext":"m4a","abr":128,"filesize":500},
              {"protocol":"https","url":"https://cdn/both.mp4","vcodec":"avc1.4d401e","acodec":"mp4a.40.2","ext":"mp4","height":720,"tbr":1200,"filesize":900}
            ]}
        """.trimIndent()
        val info = YtDlp.mediaInfoFrom(dump)
        assertEquals("only the single-file video is a video", 1, info.muxed().size)
        assertEquals(720, info.muxed().first().height)
        assertTrue("the separate audio is still offered as audio", info.audio().any { it.ext == "m4a" })
        assertFalse("no video-only stream may survive", info.streams.any { it.kind == MediaStream.Kind.VIDEO })
    }

    @Test
    fun aLinkWithNothingSingleFileIsRefusedWithAReason() {
        // Video only, in one piece per resolution and nothing to play it with: there is
        // no encoder here, so the honest answer is a sentence, not a broken download.
        val dump = """
            {"title":"Video only","formats":[
              {"protocol":"https","url":"https://cdn/v.mp4","vcodec":"avc1","acodec":"none","ext":"mp4","height":1080},
              {"protocol":"dash","url":"https://cdn/d.mpd","vcodec":"avc1","acodec":"none","ext":"mp4","height":720}
            ]}
        """.trimIndent()
        val failure = runCatching { YtDlp.mediaInfoFrom(dump) }.exceptionOrNull()
        assertTrue("expected a refusal, got ${failure?.message}", failure is NotAvailable)
        assertTrue("the reason must mention the missing join", failure!!.message!!.contains("join"))
    }

    @Test
    fun separateAudioAloneIsStillWorthOffering() {
        // A video-only format is never offered, but the audio beside it is a real file
        // the user can save, so the link is not refused outright.
        val dump = """
            {"title":"Split","formats":[
              {"protocol":"https","url":"https://cdn/v.mp4","vcodec":"avc1","acodec":"none","ext":"mp4","height":1080},
              {"protocol":"https","url":"https://cdn/a.m4a","vcodec":"none","acodec":"mp4a","ext":"m4a","abr":128,"filesize":500}
            ]}
        """.trimIndent()
        val info = YtDlp.mediaInfoFrom(dump)
        assertTrue("no video may be offered", info.muxed().isEmpty())
        assertEquals(1, info.audio().size)
        assertEquals(128, info.audio().first().bitrateKbps)
    }

    @Test
    fun oneRowPerResolutionKeepingTheBestOfEach() {
        val dump = """
            {"title":"Many","formats":[
              {"protocol":"https","url":"https://cdn/720a.mp4","vcodec":"avc1","acodec":"mp4a","ext":"mp4","height":720,"tbr":900},
              {"protocol":"https","url":"https://cdn/720b.mp4","vcodec":"avc1","acodec":"mp4a","ext":"mp4","height":720,"tbr":1500},
              {"protocol":"https","url":"https://cdn/360.mp4","vcodec":"avc1","acodec":"mp4a","ext":"mp4","height":360,"tbr":500}
            ]}
        """.trimIndent()
        val info = YtDlp.mediaInfoFrom(dump)
        assertEquals(2, info.muxed().size)
        assertEquals(720, info.muxed().first().height)
        assertEquals("the higher bitrate wins at the same height", 1500, info.muxed().first().bitrateKbps)
    }
}

/** Version comparison for the "this payload is too old to read the site" rule. */
class YtDlpVersionTest {
    @Test
    fun anOlderPayloadIsOlder() {
        assertTrue(YtDlp.isOlderThan("2025.11.12", "2026.10.21"))
        assertTrue(YtDlp.isOlderThan("2026.10.20", "2026.10.21"))
        assertTrue(YtDlp.isOlderThan("2026.9.30", "2026.10.21"))
    }

    @Test
    fun aCurrentPayloadIsNotOlder() {
        assertFalse(YtDlp.isOlderThan("2026.10.21", "2026.10.21"))
        assertFalse(YtDlp.isOlderThan("2026.12.01", "2026.10.21"))
        assertFalse(YtDlp.isOlderThan("2027.1.1", "2026.10.21"))
    }
}
