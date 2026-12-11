package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The clip the on-phone check uses, and the only part of the demux a JVM test can
 * honestly assert: that the file ships and is a real MP4 with a picture and a sound
 * track. MediaExtractor and MediaMuxer are stubs under Robolectric, so the demux
 * itself is proven by the in-app check on a real device, not here.
 */
class DemuxClipTest {

    private fun clip(): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("demux-clip.mp4")?.readBytes()
            ?: File("src/main/assets/demux-clip.mp4").readBytes()

    @Test
    fun theClipShipsAndLooksLikeAnMp4() {
        val bytes = clip()
        assertTrue("the clip is missing or empty", bytes.size > 10_000)
        assertEquals("ftyp", String(bytes.copyOfRange(4, 8), Charsets.US_ASCII))
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue("no video track in the clip", text.contains("avc1"))
        assertTrue("no audio track in the clip", text.contains("mp4a"))
    }
}
