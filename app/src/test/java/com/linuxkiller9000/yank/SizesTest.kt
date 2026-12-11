package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The sizes on the format list, and the score a Spotify match needs. */
@RunWith(RobolectricTestRunner::class)
class SizesTest {

    private fun video(height: Int, kbps: Int) =
        MediaStream("https://example.invalid/v$height", MediaStream.Kind.VIDEO, height, "avc1", "mp4", kbps, null)

    private fun audio(kbps: Int) =
        MediaStream("https://example.invalid/a", MediaStream.Kind.AUDIO, 0, "mp4a", "m4a", kbps, null)

    /** Four minutes, the length of the video on his sheet. */
    private val duration = 240L

    @Test
    fun aWildBitrateGivesNoSizeInsteadOfAWrongOne() {
        // His sheet: 1080p 26.7 MB next to 240p 2.3 GB and 144p 1.3 GB.
        // The first four are his sheet's own figures, worked back to kbps.
        val streams = Sources.withSizes(
            listOf(video(1080, 890), video(720, 307), video(480, 230), video(360, 173), video(240, 76666), video(144, 43000), audio(128)),
            duration
        )
        val byHeight = streams.associateBy { it.height }
        assertEquals("1080p size lost", 26_700_000L, byHeight.getValue(1080).sizeBytes)
        assertNull("an impossible 240p size was kept", byHeight.getValue(240).sizeBytes)
        assertNull("an impossible 144p size was kept", byHeight.getValue(144).sizeBytes)
        println("SIZES " + streams.joinToString { "${it.height}:${it.sizeBytes}" })
    }

    @Test
    fun aSmallerResolutionIsNeverBiggerThanALargerOne() {
        // 480p claims more than 720p: one of them is wrong, and the smaller one goes.
        val streams = listOf(
            video(720, 1200).copy(sizeBytes = 9_000_000L),
            video(480, 2400).copy(sizeBytes = 12_000_000L),
            video(360, 600).copy(sizeBytes = 4_000_000L)
        )
        val fixed = Sources.dropOutOfLineSizes(streams).associateBy { it.height }
        assertNull("480p kept a size larger than 720p", fixed.getValue(480).sizeBytes)
        assertEquals(9_000_000L, fixed.getValue(720).sizeBytes)
        assertEquals(4_000_000L, fixed.getValue(360).sizeBytes)
    }

    @Test
    fun aSaneEstimateSurvives() {
        val streams = Sources.withSizes(listOf(video(240, 400), audio(128)), duration)
        assertEquals(12_000_000L, streams.first { it.height == 240 }.sizeBytes)
        assertTrue(streams.first { it.height == 0 }.sizeBytes!! > 0)
    }

    @Test
    fun anExactArtistAndTitleAlwaysClearsTheBar() {
        val score = Sources.trackScore(
            "Alexander Rybak",
            "Fairytale",
            "Alexander Rybak - Fairytale (Official Music Video)"
        )
        println("SCORE exact=$score")
        assertTrue("an exact match scored $score", score >= 0.55)

        val second = Sources.trackScore("Blanco", "Every Little Thing", "Blanco - Every Little Thing (Lyrics)")
        println("SCORE second=$second")
        assertTrue("an exact match scored $second", second >= 0.55)

        val cover = Sources.trackScore("Blanco", "Every Little Thing", "Every Little Thing (cover by someone else)")
        println("SCORE cover=$cover")
        assertTrue("a cover outscored the real track", cover < second)
    }

    // The unit fix: bits per second in, kilobits out, without a magnitude guess.
    @Test
    fun bitsPerSecondBecomeKilobits() {
        assertEquals(854, Sources.kbpsFromBps(854_000))
        assertEquals(44, Sources.kbpsFromBps(44_000))
        assertEquals(128, Sources.kbpsFromBps(128_000))
        assertEquals(128, Sources.kbpsFromBps(128))
        assertEquals(0, Sources.kbpsFromBps(0))
        // His 240p row: 77,600 bps is 77 kbps, which is 2.3 MB, not 2.3 GB.
        val four = Sources.withSizes(listOf(video(240, Sources.kbpsFromBps(77_600)), audio(48)), duration)
        val size = four.first { it.height == 240 }.sizeBytes
        println("SIZES 240p from bps = $size")
        assertTrue("240p should be about 2.3 MB, was $size", size != null && size in 2_000_000L..2_600_000L)
    }

    // A link with no separate audio stream must not offer the video as "Audio only".
    @Test
    fun aLinkWithOnlyAVideoOffersItsSoundThroughTheDemux() {
        val muxed = MediaStream("https://example.invalid/m", MediaStream.Kind.MUXED, 360, "avc1", "mp4", 700, 5_000_000L)
        val info = MediaInfo("t", "u", 60, listOf(muxed), emptyList(), "Site")
        // No separate audio track, so the sound can only come out of the video itself.
        val audio = Sources.options(info, audioOnly = true)
        assertEquals(1, audio.size)
        assertEquals("a:muxed", audio.first().selector)
        val plan = Sources.pick(info, audio.first().selector, wantVideo = false, capHeight = 0)
        assertTrue("the plan must demux the video, not pretend it is audio", plan.demux)
        assertNotNull(plan.muxed)
        val both = Sources.options(info, audioOnly = false)
        assertTrue("the video row disappeared", both.any { it.video })
    }

    @Test
    fun aLinkWithNothingAtAllIsRefused() {
        val info = MediaInfo("t", "u", 60, emptyList(), emptyList(), "Site")
        assertTrue(runCatching { Sources.options(info, audioOnly = true) }.isFailure)
        assertTrue(runCatching { Sources.options(info, audioOnly = false) }.isFailure)
    }
}
