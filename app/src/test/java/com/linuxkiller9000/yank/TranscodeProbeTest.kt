package com.linuxkiller9000.yank

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The probe is the only thing between him and a broken file, so it has to refuse rather
 * than guess: a file that is not media at all must fail loudly and leave nothing behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TranscodeProbeTest {

    @Test
    fun somethingThatIsNotMediaFailsLoudly() {
        val work = File.createTempFile("yank-work", "").apply { delete(); mkdirs() }
        val junk = File(work, "capture.webm").apply { writeText("this is not a video, it is a note") }
        assertThrows(Transcode.TranscodeFailure::class.java) {
            Transcode.webmToMp4(junk, work)
        }
        assertFalse("nothing should be left claiming to be a converted file", File(work, "capture.mp4").exists())
    }

    @Test
    fun theProbeRefusesAFileWithNoDuration() {
        val junk = File.createTempFile("yank-junk", ".mp4").apply { writeText("nope") }
        assertThrows(Transcode.TranscodeFailure::class.java) {
            Transcode.verify(junk, wantVideo = true)
        }
    }
}
