package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A file that is not an MP4 is not automatically "not a media file".
 *
 * This is the check that told him a real audio download was not media at all: it walked
 * MP4 boxes on a WebM and reported the four bytes at offset 4 as if they were a container
 * name, which render as nothing. A WebM, an Ogg, an MP3, a FLAC or a transport stream is
 * media, and only a body that is really text should be refused.
 */
class ContainerSniffTest {

    private fun file(vararg bytes: Int): File {
        val f = File.createTempFile("yank-container", ".bin")
        f.writeBytes(ByteArray(maxOf(64, bytes.size)).also { arr ->
            bytes.forEachIndexed { i, b -> arr[i] = b.toByte() }
        })
        return f
    }

    @Test
    fun aWebmIsMediaNotRubbish() {
        val webm = file(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x86, 0x81, 0x01, 0x42, 0xF7, 0x81)
        assertEquals("webm", Media.sniffContainer(webm.readBytes().copyOf(16)))
        assertNull("a WebM must not be refused as 'not a media file'", Media.containerProblem(webm))
    }

    @Test
    fun theOtherRealContainersAreNamed() {
        assertEquals("ogg", Media.sniffContainer(file(0x4F, 0x67, 0x67, 0x53, 0, 2, 0, 0, 0, 0, 0, 0).readBytes().copyOf(16)))
        assertEquals("mp3", Media.sniffContainer(file(0x49, 0x44, 0x33, 4, 0, 0, 0, 0, 0, 0, 0, 0).readBytes().copyOf(16)))
        assertEquals("flac", Media.sniffContainer(file(0x66, 0x4C, 0x61, 0x43, 0, 0, 0, 22, 0, 0, 0, 0).readBytes().copyOf(16)))
        assertEquals("mp4", Media.sniffContainer(file(0, 0, 0, 0x20, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D).readBytes().copyOf(16)))
        assertEquals("ts", Media.sniffContainer(file(0x47, 0x40, 0x00, 0x10, 0, 0, 0, 0, 0, 0, 0, 0).readBytes().copyOf(16)))
        assertNull("text is not a container", Media.sniffContainer(file(0x7B, 0x22, 0x65, 0x72, 0x72, 0x6F, 0x72, 0x22, 0, 0, 0, 0).readBytes().copyOf(16)))
    }

    @Test
    fun aSoundCloudMp3IsMediaNotRubbish() {
        // An MP3 with an ID3 header: bytes 4..7 are the version, flags and size, all
        // non-printable. The old MP4-only walk called exactly this "not a media file at
        // all (it starts with \"\")", which is the message he saw on a real download.
        val mp3 = file(0x49, 0x44, 0x33, 0x04, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFB)
        assertNull("an MP3 must not be refused as 'not a media file'", Media.containerProblem(mp3))
    }

    @Test
    fun aRealErrorBodyIsRefusedAndSaysWhatArrived() {
        val json = File.createTempFile("yank-json", ".bin").apply { writeText("""{"error":"no such track"}""") }
        val problem = Media.containerProblem(json)
        assertNotNull("a JSON error body must still be refused", problem)
        assertTrue("the message should show what arrived: $problem", problem!!.contains("{\"error\""))
    }

    @Test
    fun aTruncatedMp4IsStillCaught() {
        // ftyp box claiming 32 bytes, then an mdat claiming 10 MB in a 64 byte file.
        val bytes = mutableListOf<Int>()
        bytes.addAll(listOf(0, 0, 0, 0x20, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D))
        bytes.addAll(List(20) { 0 })
        bytes.addAll(listOf(0, 0xA0, 0x00, 0x00, 0x6D, 0x64, 0x61, 0x74))
        bytes.addAll(List(32) { 0 })
        val truncated = file(*bytes.toIntArray())
        val problem = Media.containerProblem(truncated)
        assertNotNull("a truncated MP4 must still be refused", problem)
        assertTrue("the reason should name the section: $problem", problem!!.contains("mdat"))
    }
}
