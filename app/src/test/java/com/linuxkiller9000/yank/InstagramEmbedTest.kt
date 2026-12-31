package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The embed page is where a signed-out request still finds a post, and it does not put
 * the post in the document as plain JSON: it puts it inside one JSON string, so every
 * quote in it is escaped. These are the shapes taken off the live page for the reel he
 * reported (DhbvqDLRok-) and for a carousel, cut down to the part that decides.
 *
 * Robolectric, because the parse is org.json and the plain android.jar in a host test
 * is a stub that throws instead of parsing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class InstagramEmbedTest {

    private val code = "Detn5t1oZio"

    private fun embed(contextJson: String) = """
        <!DOCTYPE html><html><body><script type="application/json" data-sjs>
        {"require":[["ScheduledServerJS","handle",null,[{"__bbox":{"result":{"data":{
        "contextJSON":"$contextJson","__isStreamed":true}}}]]]}
        </script></body></html>
    """.trimIndent()

    /** A reel, in the escaped shape the live embed uses: \" and \\\/ and \\u0026. */
    private val reel = embed(
        """{\"context\":{\"type\":\"GraphVideo\",\"shortcode\":\"Detn5t1oZio\"},\"gql_data\":{\"shortcode_media\":{\"__typename\":\"GraphVideo\",\"shortcode\":\"Detn5t1oZio\",\"is_video\":true,\"video_url\":\"https:\\\/\\\/scontent-atl3-1.cdninstagram.com\\\/o1\\\/v\\\/clip.mp4?_nc_cat=107\\u0026oe=abc\",\"display_url\":\"https:\\\/\\\/scontent-atl3-1.cdninstagram.com\\\/v\\\/poster.jpg\"}}}"""
    )

    /** The same page for a photo post: no video, a picture, nothing else changed. */
    private val photo = embed(
        """{\"context\":{\"type\":\"GraphImage\",\"shortcode\":\"Detn5t1oZio\"},\"gql_data\":{\"shortcode_media\":{\"__typename\":\"GraphImage\",\"shortcode\":\"Detn5t1oZio\",\"is_video\":false,\"display_url\":\"https:\\\/\\\/scontent-atl3-1.cdninstagram.com\\\/v\\\/picture.jpg\"}}}"""
    )

    /** A carousel whose cover is a poster frame, which is a video post in disguise. */
    private val carouselWithAVideo = embed(
        """{\"context\":{\"type\":\"GraphSidecar\"},\"gql_data\":{\"shortcode_media\":{\"__typename\":\"GraphSidecar\",\"shortcode\":\"Detn5t1oZio\",\"is_video\":false,\"display_url\":\"https:\\\/\\\/scontent-atl3-1.cdninstagram.com\\\/v\\\/cover.jpg\",\"edge_sidecar_to_children\":{\"edges\":[{\"node\":{\"__typename\":\"GraphVideo\",\"is_video\":true,\"video_url\":\"https:\\\/\\\/cdn\\\/v.mp4\"}}]}}}}"""
    )

    @Test
    fun theEscapedContextJsonIsParsedAndItsVideoUrlComesBackClean() {
        val post = Own.instagramContextPost(reel)
        assertNotNull("the embed's own JSON was not found", post)
        assertEquals("Detn5t1oZio", post!!.optString("shortcode"))
        val link = Own.instagramMediaUrl(reel, code)
        assertNotNull("no video url out of the embed", link)
        assertEquals(
            "the url still carries its escapes: $link",
            "https://scontent-atl3-1.cdninstagram.com/o1/v/clip.mp4?_nc_cat=107&oe=abc",
            link
        )
        assertFalse("a leftover escape in the url: $link", link!!.contains("\\"))
        assertTrue("the embed carries the post", Own.instagramHasPost(reel, code))
    }

    @Test
    fun aPhotoPostGivesItsPictureAndNoVideoUrl() {
        assertNull("a photo post has no video url", Own.instagramMediaUrl(photo, code))
        assertEquals(
            "https://scontent-atl3-1.cdninstagram.com/v/picture.jpg",
            Own.instagramEmbedStill(photo)
        )
        assertTrue("the embed carries the post", Own.instagramHasPost(photo, code))
    }

    @Test
    fun aReelIsNeverTakenAsAPhotoEvenUnderAPostLink() {
        // A reel pasted as /p/ looks like a photo link. Its poster frame is not the post.
        assertNull("a reel's poster frame must not be saved as a picture", Own.instagramEmbedStill(reel))
        assertNull("a carousel with a video in it is not a photo post", Own.instagramEmbedStill(carouselWithAVideo))
    }

    @Test
    fun aPageWithoutContextJsonSaysSoInsteadOfPretending() {
        val shell = "<!DOCTYPE html><html><body>" + "application shell ".repeat(2000) + "</body></html>"
        assertNull(Own.instagramContextPost(shell))
        assertNull(Own.instagramMediaUrl(shell, code))
        assertFalse("a shell is not a post", Own.instagramHasPost(shell, code))
    }
}
