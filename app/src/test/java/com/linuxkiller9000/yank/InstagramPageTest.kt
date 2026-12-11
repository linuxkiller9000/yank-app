package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What counts as a post page. The classifier used to look for the word "login", which
 * Instagram ships in every page, signed in or not, so a 718 KB post document was being
 * thrown away as a wall. These are the shapes that decide it instead.
 */
class InstagramPageTest {

    private val code = "Detn5t1oZio"

    @Test
    fun aPageWithTheSharedDataAndAVideoUrlIsAPost() {
        val body = """
            <html><script>window._sharedData = {"entry_data":{"PostPage":[{"graphql":{"shortcode_media":{
            "shortcode":"Detn5t1oZio","is_video":true,"video_url":"https:\/\/scontent.cdninstagram.com\/v\/clip.mp4?_nc_cat=1\u0026oe=abc",
            "display_url":"https:\/\/scontent.cdninstagram.com\/v\/pic.jpg"}}}]}};</script>
            <a href="/accounts/login/">Log in</a></html>
        """.trimIndent()
        val link = Own.instagramMediaUrl(body, code)
        assertNotNull("the video url should be found", link)
        assertTrue("the url should be unescaped: $link", link!!.startsWith("https://scontent.cdninstagram.com/"))
        assertFalse("no leftover escape in the url: $link", link.contains("\\u0026"))
        assertTrue("this is a post page even though it mentions logging in", Own.instagramHasPost(body, code))
    }

    @Test
    fun aVideoVersionsBlobIsEnough() {
        val body = """
            {"data":{"xdt_api__v1__media__shortcode__web_info":{"items":[{"code":"Detn5t1oZio",
            "video_versions":[{"type":101,"url":"https://scontent.cdninstagram.com/v/high.mp4"}]}]}}}
        """.trimIndent()
        assertEquals(
            "https://scontent.cdninstagram.com/v/high.mp4",
            Own.instagramMediaUrl(body, code)
        )
        assertTrue(Own.instagramHasPost(body, code))
    }

    @Test
    fun aSmallLoginPageIsNotAPost() {
        val body = "<html><body>Log in to Instagram. <a href=\"/accounts/login/\">Log in</a></body></html>"
        assertEquals(null, Own.instagramMediaUrl(body, code))
        assertFalse(Own.instagramHasPost(body, code))
    }

    @Test
    fun aBigPageWithoutThePostIsNotAPost() {
        val body = "<html><body>" + "navigation ".repeat(2000) + "</body></html>"
        assertFalse(Own.instagramHasPost(body, code))
    }
}
