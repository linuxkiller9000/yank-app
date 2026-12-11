package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a site handed us on its page, and how it joins what the user already had. */
class PageCookiesTest {

    private fun reply(vararg cookies: String) = Net.Reply(
        200,
        "",
        "https://www.tiktok.com/@someone/video/1",
        if (cookies.isEmpty()) emptyMap() else mapOf("Set-Cookie" to cookies.toList())
    )

    @Test
    fun aPageCookieIsKeptWithoutItsAttributes() {
        PageCookies.forget()
        PageCookies.remember("tiktok", reply("tt_chain_token=abc123; Path=/; Secure; HttpOnly"))
        val kept = PageCookies.forSite("tiktok")
        assertEquals("tt_chain_token=abc123", kept)
    }

    @Test
    fun laterCookiesWinByNameAndNothingIsDuplicated() {
        val merged = PageCookies.merge("tt_webid=old; msToken=keep", "tt_webid=new")
        assertTrue(merged.contains("tt_webid=new"))
        assertTrue(merged.contains("msToken=keep"))
        assertEquals(1, Regex("tt_webid=").findAll(merged).count())
    }

    @Test
    fun anEmptyPairIsNotSent() {
        assertEquals("a=1", PageCookies.merge("a=1", ""))
        assertEquals("a=1", PageCookies.merge("", "a=1"))
    }

    @Test
    fun aResponseWithNoCookiesChangesNothing() {
        PageCookies.forget()
        PageCookies.remember("facebook", reply())
        assertNull(PageCookies.forSite("facebook"))
    }
}
