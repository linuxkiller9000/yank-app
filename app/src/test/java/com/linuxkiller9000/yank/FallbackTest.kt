package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A stream that arrives with other file URLs keeps them in the order the site listed
 * them, once each, with its own URL first. That order is what the transfer walks when
 * a CDN refuses the first one.
 */
class FallbackTest {

    private fun stream(url: String, alternates: List<String> = emptyList()) =
        MediaStream(url, MediaStream.Kind.MUXED, 0, "avc", "mp4", 0, null, false, alternates)

    @Test
    fun theStreamsOwnUrlComesFirst() {
        val urls = Native.fileUrls(stream("https://a/1", listOf("https://b/2", "https://c/3")))
        assertEquals(listOf("https://a/1", "https://b/2", "https://c/3"), urls)
    }

    @Test
    fun duplicatesAndBlanksAreDropped() {
        val urls = Native.fileUrls(
            stream("https://a/1", listOf("https://a/1", "", "https://b/2", "https://b/2"))
        )
        assertEquals(listOf("https://a/1", "https://b/2"), urls)
    }

    @Test
    fun aStreamWithNoAlternatesIsJustItself() {
        assertEquals(listOf("https://a/1"), Native.fileUrls(stream("https://a/1")))
    }
}
