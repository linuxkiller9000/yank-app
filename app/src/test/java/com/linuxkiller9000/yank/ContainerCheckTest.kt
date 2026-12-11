package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * The check that stops a truncated download being reported as a success. A file whose
 * sections run past its own length is the exact shape of "first frame, then Failed to
 * load video", and it is caught here without a phone.
 */
class ContainerCheckTest {

    private fun box(type: String, size: Int, payload: Int = 0): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write((size ushr 24) and 0xFF)
        out.write((size ushr 16) and 0xFF)
        out.write((size ushr 8) and 0xFF)
        out.write(size and 0xFF)
        out.write(type.toByteArray(Charsets.ISO_8859_1))
        repeat(payload) { out.write(0) }
        return out.toByteArray()
    }

    private fun file(bytes: ByteArray): File =
        File.createTempFile("yank-container", ".mp4").apply { writeBytes(bytes) }

    @Test
    fun aWholeFilePasses() {
        val bytes = box("ftyp", 16, 8) + box("moov", 24, 16) + box("mdat", 32, 24)
        assertNull(Media.containerProblem(file(bytes)))
    }

    @Test
    fun aFileThatStopsInsideItsMediaSectionIsCaught() {
        // mdat announces 32 bytes but only 8 of them are there: a download that stopped.
        val whole = box("ftyp", 16, 8) + box("moov", 24, 16) + box("mdat", 32, 24)
        val cut = whole.copyOf(whole.size - 16)
        val problem = Media.containerProblem(file(cut))
        println("TRUNCATED: $problem")
        assertNotNull("a truncated file must be caught", problem)
    }

    @Test
    fun aWebPageSavedAsVideoIsCaught() {
        val problem = Media.containerProblem(file("<!DOCTYPE html><html>nope</html>".toByteArray()))
        println("HTML: $problem")
        assertNotNull("an error page must not pass as a video", problem)
    }

    @Test
    fun anEmptyFileIsCaught() {
        assertEquals("The file is empty.", Media.containerProblem(file(ByteArray(0))))
    }

    @Test
    fun aFinalBoxThatRunsToTheEndIsLegal() {
        // size 0 means "to the end of the file" and is used by some encoders.
        val bytes = box("ftyp", 16, 8) + box("moov", 24, 16) + box("mdat", 0, 0) + ByteArray(40)
        assertNull(Media.containerProblem(file(bytes)))
    }
}
