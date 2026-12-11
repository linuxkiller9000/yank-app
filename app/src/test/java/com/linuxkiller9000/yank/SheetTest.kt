package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The format sheet's choice of default row, and how a size is written. */
@RunWith(RobolectricTestRunner::class)
class SheetTest {

    private fun video(height: Int, size: Long?) = Option(
        label = "${height}p",
        detail = "mp4 · H.264",
        selector = "v:$height",
        video = true,
        sizeBytes = size
    )

    private fun audio(size: Long?) = Option("Audio only", "m4a · 128 kbps", "a:m4a", false, size)

    @Test
    fun theSuggestedRowIsTheBestThatFitsAPhone() {
        val options = listOf(video(2160, 900_000_000), video(1080, 26_700_000), video(720, 9_210_000), audio(3_840_000))
        assertEquals(1, Engine.suggestedIndex(options, audioOnly = false))
    }

    @Test
    fun aResolutionNobodyCanSizeIsNotSuggested() {
        val options = listOf(video(2160, null), video(1080, null), video(720, 9_210_000), audio(3_840_000))
        assertEquals(2, Engine.suggestedIndex(options, audioOnly = false))
    }

    @Test
    fun audioOnlySuggestsTheAudioRow() {
        val options = listOf(audio(3_840_000))
        assertEquals(0, Engine.suggestedIndex(options, audioOnly = true))
    }

    @Test
    fun sizesSayWhetherTheyAreKnown() {
        val text = FormatSheet.sizeText(26_700_000)
        assertTrue("an estimate should be marked with ~: $text", text.startsWith("~"))
        assertTrue("an estimate should carry a size: $text", text.length > 2)
        assertEquals("?", FormatSheet.sizeText(null))
        assertEquals("?", FormatSheet.sizeText(0))
        println("SHEET " + listOf(26_700_000L, 9_210_000L, null).map { FormatSheet.sizeText(it) })
    }

    @Test
    fun aLinkWithNothingToOfferSuggestsNothing() {
        assertTrue(Engine.suggestedIndex(emptyList(), audioOnly = false) == -1)
    }
}
