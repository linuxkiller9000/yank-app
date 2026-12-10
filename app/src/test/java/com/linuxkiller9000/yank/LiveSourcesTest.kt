package com.linuxkiller9000.yank

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the real extractor against real links. This is the check that matters:
 * the app ships this code, so this test asks YouTube and SoundCloud exactly what
 * the phone will ask them. It needs the network, so it skips itself when the
 * machine is offline.
 */
class LiveSourcesTest {

    private fun online(): Boolean = runCatching {
        Net.get("https://www.youtube.com/generate_204", emptyMap(), 8000).code in 200..399
    }.getOrDefault(false)

    private fun youtubeBlockedByIp(): Boolean = runCatching {
        Sources.info("https://www.youtube.com/watch?v=aqz-KE-bpKQ")
        false
    }.getOrElse { t ->
        val message = (t.message ?: "").lowercase()
        println("YOUTUBE extraction said: ${t.message}")
        message.contains("bot") || message.contains("sign in") || message.contains("signed in")
    }

    @Test
    fun youtubeOffersVideoAndAudio() {
        assumeTrue("no network here", online())
        assumeTrue("this machine's IP is blocked by YouTube's bot check", !youtubeBlockedByIp())
        val info = Sources.info("https://www.youtube.com/watch?v=aqz-KE-bpKQ")
        println("YOUTUBE title=${info.title} duration=${info.durationSec}s")
        info.streams.forEach { println("  stream kind=${it.kind} h=${it.height} codec=${it.codec} ext=${it.ext} kbps=${it.bitrateKbps} size=${it.sizeBytes}") }
        assertTrue("no video stream", info.videoOnly().isNotEmpty())
        assertTrue("no audio stream", info.audio().isNotEmpty())
        assertTrue("no h.264 video", info.videoOnly().any { it.isAvc })
        assertTrue("no m4a audio", info.audio().any { it.isAac })

        val options = Sources.options(info, audioOnly = false)
        println("YOUTUBE options=" + options.map { "${it.label} (${it.detail}) -> ${it.selector}" })
        assertTrue("no options offered", options.size >= 2)

        val plan = Sources.pick(info, options.first { it.video }.selector, wantVideo = true, capHeight = 0)
        assertTrue("pick gave no video", plan.video != null)
        assertTrue("pick gave no audio to join", plan.audio != null)
    }

    @Test
    fun youtubeBytesActuallyDownload() {
        assumeTrue("no network here", online())
        assumeTrue("this machine's IP is blocked by YouTube's bot check", !youtubeBlockedByIp())
        val info = Sources.info("https://www.youtube.com/watch?v=aqz-KE-bpKQ")
        val audio = info.audio().firstOrNull { it.isAac } ?: info.audio().first()
        val target = File.createTempFile("yank-live", ".m4a")
        try {
            val bytes = Net.download(
                audio.url,
                mapOf("User-Agent" to Net.MOBILE_UA, "Range" to "bytes=0-262143"),
                target,
                { _, _ -> }
            )
            println("YOUTUBE audio bytes=$bytes head=${target.readBytes().take(12).joinToString(" ") { b -> "%02x".format(b) }}")
            assertTrue("nothing downloaded", bytes > 100_000)
            val head = target.readBytes()
            // An MP4/M4A starts with a size field then 'ftyp'.
            assertTrue("not an mp4 container", String(head, 4, 4, Charsets.US_ASCII) == "ftyp")
        } finally {
            target.delete()
        }
    }

    @Test
    fun soundcloudOffersAudio() {
        assumeTrue("no network here", online())
        val info = Sources.info("https://soundcloud.com/forss/flickermood")
        println("SOUNDCLOUD title=${info.title} duration=${info.durationSec}s")
        info.streams.forEach { println("  stream kind=${it.kind} codec=${it.codec} ext=${it.ext} kbps=${it.bitrateKbps}") }
        assertTrue("no audio stream", info.audio().isNotEmpty())
        val options = Sources.options(info, audioOnly = true)
        println("SOUNDCLOUD options=" + options.map { "${it.label} (${it.detail}) -> ${it.selector}" })
        assertTrue("no options", options.isNotEmpty())

        val plan = Sources.pick(info, options.first().selector, wantVideo = false, capHeight = 0)
        assertTrue("no audio chosen", plan.audio != null || plan.muxed != null)
        val audio = plan.audio ?: plan.muxed!!
        val target = File("/tmp/sc-live-test.frag")
        try {
            var piecesDone = 0L
            Hls.download(
                audio.url,
                mapOf("User-Agent" to Net.MOBILE_UA),
                target,
                onProgress = { done, _ -> piecesDone = done }
            )
            val bytes = target.length()
            println("SOUNDCLOUD hls pieces=$piecesDone bytes=$bytes head=" +
                target.readBytes().take(12).joinToString(" ") { b -> "%02x".format(b) })
            assertTrue("nothing downloaded", bytes > 100_000)
            assertTrue("no fmp4 header", String(target.readBytes(), 4, 4, Charsets.US_ASCII) == "ftyp")
        } finally {
            // kept on disk on purpose so the host can check it with ffprobe
        }
    }
}
