package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every shape a share actually produces, and the shapes that are not a post at all. */
class InstagramLinkTest {

    private fun post(url: String) = Own.instagramPost(url)

    @Test
    fun thePlainShapesCarryTheirShortcode() {
        assertEquals("CxYz1234567", post("https://www.instagram.com/p/CxYz1234567/")?.first)
        assertEquals("CxYz1234567", post("https://www.instagram.com/reel/CxYz1234567/")?.first)
        assertEquals("CxYz1234567", post("https://www.instagram.com/reels/CxYz1234567")?.first)
        assertEquals("CxYz1234567", post("https://www.instagram.com/tv/CxYz1234567/")?.first)
    }

    @Test
    fun queryStringsFragmentsAndSubdomainsDoNotMatter() {
        assertEquals("CxYz1234567", post("https://www.instagram.com/reel/CxYz1234567/?igsh=abc&utm_source=copy")?.first)
        assertEquals("CxYz1234567", post("https://m.instagram.com/p/CxYz1234567/#comments")?.first)
        assertEquals("CxYz1234567", post("https://instagram.com/p/CxYz1234567")?.first)
        assertEquals("CxYz1234567", post("instagram.com/p/CxYz1234567/")?.first)
        assertEquals("CxYz1234567", post("www.instagram.com/reel/CxYz1234567/")?.first)
    }

    @Test
    fun aShareLinkIsFollowedRatherThanParsed() {
        val share = post("https://www.instagram.com/share/reel/BAH1234xyz/")
        assertTrue("a share link has no code of its own", share == null || share.first.isEmpty() || share.second)
        val opaque = post("https://www.instagram.com/share/BAH1234xyz")
        assertTrue("an opaque share token must be followed", opaque != null && opaque.second)
    }

    @Test
    fun aStoryIsANumericMediaId() {
        val story = post("https://www.instagram.com/stories/someone/3123456789012345678/?hl=en")
        assertEquals("3123456789012345678", story?.third)
        assertEquals("", story?.first)
    }

    @Test
    fun aBareShortcodeOnItsOwnWorks() {
        assertEquals("CxYz1234567", post("CxYz1234567")?.first)
    }

    @Test
    fun aProfileOrAnExplorePageIsNotAPost() {
        assertNull("a profile link is not a post", post("https://www.instagram.com/someusername/"))
        assertNull("explore is not a post", post("https://www.instagram.com/explore/tags/cats/"))
        assertNull("nothing at all", post(""))
    }
}
