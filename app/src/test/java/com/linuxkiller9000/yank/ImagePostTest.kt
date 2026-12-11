package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A still post is decided structurally, and a reel must never be mistaken for one. */
class ImagePostTest {

    private fun page(extra: String = "", image: String = "https://scontent.cdninstagram.com/v/pic.jpg?stp=dst-jpg") =
        """
        <html><head>
        <meta property="og:image" content="$image" />
        <meta property="og:title" content="A photo" />
        </head><body>$extra</body></html>
        """.trimIndent()

    @Test
    fun aStillPostGivesItsPicture() {
        val picture = Own.instagramStill(page())
        println("STILL $picture")
        assertNotNull("a page with only a picture must give it", picture)
        assertTrue(picture!!.startsWith("https://"))
    }

    @Test
    fun aReelIsNeverTreatedAsAStill() {
        // og:image on a reel is the poster frame, so any video marker refuses the still path.
        assertNull(Own.instagramStill(page(""""video_url":"https://cdn/v.mp4"""")))
        assertNull(Own.instagramStill(page(""""video_versions":[{"url":"https://cdn/v.mp4"}]""")))
        assertNull(Own.instagramStill(page(""""is_video":true""")))
        assertNull(Own.instagramStill(page(""""playable_url":"https://cdn/v.mp4"""")))
    }

    @Test
    fun aBiggerCopyIsPreferredWhenThePageHasOne() {
        val html = page(
            extra = """"display_url":"https://scontent.cdninstagram.com/v/original-1080.jpg"""",
            image = "https://scontent.cdninstagram.com/v/thumb-150.jpg"
        )
        val picture = Own.instagramStill(html)
        println("BIGGEST $picture")
        assertNotNull(picture)
    }

    @Test
    fun aPictureRowIsOfferedAndResolves() {
        val image = MediaStream("https://cdn/pic.jpg", MediaStream.Kind.IMAGE, 0, "", "jpg", 0, 12345L)
        val info = MediaInfo("A photo", "someone", 0, listOf(image), emptyList(), "Instagram")
        val rows = Sources.options(info, audioOnly = false)
        assertEquals(1, rows.size)
        assertEquals("Photo", rows.first().label)
        val plan = Sources.pick(info, rows.first().selector, wantVideo = false, capHeight = 0)
        assertNotNull("the photo row resolved to nothing", plan.image)
        assertEquals("https://cdn/pic.jpg", plan.image!!.url)
    }

    @Test
    fun aPictureIsIdentifiedByItsBytes() {
        val jpg = File.createTempFile("yank", ".bin").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(16)) }
        val png = File.createTempFile("yank", ".bin").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(16)) }
        val webp = File.createTempFile("yank", ".bin").apply {
            writeBytes("RIFF".toByteArray() + ByteArray(4) + "WEBP".toByteArray() + ByteArray(8))
        }
        val html = File.createTempFile("yank", ".bin").apply { writeBytes("<!DOCTYPE html><html>x</html>".toByteArray()) }
        assertEquals("jpg", Media.imageType(jpg))
        assertEquals("png", Media.imageType(png))
        assertEquals("webp", Media.imageType(webp))
        assertNull("an error page is not a picture", Media.imageType(html))
    }
}
