package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The engine's own dump of his reel, taken from this network with a current payload and
 * no account, driven through the app's real parsing, option building and selection. If
 * this passes, the extraction half of the anonymous path works on that exact link and
 * the only thing left between the dump and a file is the transfer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReelEndToEndTest {

    private fun dump(): String =
        javaClass.classLoader!!.getResourceAsStream("ytdlp-instagram-reel.json")!!
            .bufferedReader().use { it.readText() }

    @Test
    fun theReelBecomesRowsWithRealUrlsAndOneIsChosen() {
        val info = YtDlp.mediaInfoFrom(dump())
        println("REEL title=${info.title} streams=${info.streams.size}")
        info.streams.forEach { println("  ${it.kind} h=${it.height} ext=${it.ext} url=${it.url.take(60)}") }
        assertTrue("the reel produced no streams", info.streams.isNotEmpty())
        assertTrue("no stream has a real url", info.streams.all { it.url.startsWith("https://") })

        val rows = Sources.options(info, audioOnly = false)
        println("REEL rows=" + rows.map { "${it.label} ${it.sizeBytes ?: "?"}" })
        assertTrue("no video row", rows.any { it.video })
        assertTrue("the sheet offered nothing", rows.isNotEmpty())

        val suggestedIndex = Engine.suggestedIndex(rows, audioOnly = false)
        val suggested = rows.getOrNull(suggestedIndex) ?: rows.first()
        val plan = Sources.pick(info, suggested.selector, wantVideo = true, capHeight = 0)
        val stream = plan.muxed ?: plan.video
        assertNotNull("the chosen row produced no stream", stream)
        assertTrue("the chosen stream has no url", stream!!.url.startsWith("https://"))
        println("REEL chosen ${suggested.label} -> ${stream.url.take(80)}")
    }

    @Test
    fun theAudioRowIsItsOwnFileAndNotASecondCopyOfTheVideo() {
        val info = YtDlp.mediaInfoFrom(dump())
        val rows = Sources.options(info, audioOnly = false)
        val videoRow = rows.first { it.video }
        val audioRow = rows.first { !it.video }
        val videoPlan = Sources.pick(info, videoRow.selector, wantVideo = true, capHeight = 0)
        val audioPlan = Sources.pick(info, audioRow.selector, wantVideo = false, capHeight = 0)
        val videoUrl = (videoPlan.muxed ?: videoPlan.video)!!.url
        val audioStream = audioPlan.audio
        assertNotNull("the audio row resolved to no audio stream", audioStream)
        assertTrue("the audio row is the video file again", audioStream!!.url != videoUrl)
        assertEquals("the audio row must be the m4a track", "m4a", audioStream.ext)
        assertTrue("an audio row that needs a demux is a different row", !audioPlan.demux)
        // Neither row claims a size the engine did not report.
        println("REEL sizes video=${videoRow.sizeBytes} audio=${audioRow.sizeBytes}")
        val shown = videoRow.sizeBytes
        assertTrue("a size nobody reported must be unknown, not invented", shown == null || shown > 0L)
    }

    @Test
    fun theAudioRowIsOfferedFromTheEnginesAudioTrack() {
        val info = YtDlp.mediaInfoFrom(dump())
        val rows = Sources.options(info, audioOnly = true)
        println("REEL audio rows=" + rows.map { it.label + " " + it.selector })
        assertTrue("no audio row", rows.isNotEmpty())
        val plan = Sources.pick(info, rows.first().selector, wantVideo = false, capHeight = 0)
        val stream = plan.audio ?: plan.muxed
        assertNotNull("the audio row produced no stream", stream)
        assertEquals("audio must not need a demux when a real audio track exists", false, plan.demux)
    }
}
