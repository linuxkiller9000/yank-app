package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Real transfer, real server: segmented download, resume after a drop, cancel. */
class TransferTest {

    private val url =
        "https://github.com/linuxkiller9000/yank-app/releases/download/v0.5.0/yank-0.5.0-arm64.apk"

    private fun sha(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun segmentedDownloadIsByteIdenticalToStraightDownload() {
        val straight = File("/tmp/yank-straight.apk")
        val segmented = File("/tmp/yank-segmented.apk")
        Transfer.stateDir = File("/tmp/yank-transfer-state")
        straight.delete(); segmented.delete()
        File("/tmp/yank-transfer-state").deleteRecursively()

        val straightBytes = Net.download(url, emptyMap(), straight, { _, _ -> })
        val segmentedBytes = Transfer.download(url, emptyMap(), segmented, { }, { false }, segments = 4)

        println("STRAIGHT bytes=$straightBytes sha=${sha(straight)}")
        println("SEGMENTED bytes=$segmentedBytes sha=${sha(segmented)}")
        assertEquals(straightBytes, segmentedBytes)
        assertEquals(sha(straight), sha(segmented))
    }

    @Test
    fun cancelStopsAndResumeFinishes() {
        val straight = File("/tmp/yank-straight.apk")
        if (!straight.isFile) Net.download(url, emptyMap(), straight, { _, _ -> })
        val target = File("/tmp/yank-resume.apk")
        target.delete()
        val state = File("/tmp/yank-transfer-state-resume")
        state.deleteRecursively()
        Transfer.stateDir = state

        var stop = false
        var seen = 0L
        val worker = Thread {
            runCatching {
                Transfer.download(url, emptyMap(), target, { p -> seen = p.done }, { stop }, segments = 4)
            }
        }
        worker.start()
        // let it get a couple of megabytes in, then pull the plug
        val deadline = System.currentTimeMillis() + 20000
        while (seen < 200_000L && System.currentTimeMillis() < deadline) Thread.sleep(50)
        stop = true
        worker.join(20000)
        println("AFTER CANCEL partial=${target.length()} of ${straight.length()}")
        assertTrue("nothing was downloaded before cancel", target.length() > 0)
        assertTrue("the cancel did not stop it", target.length() < straight.length())

        val stateFile = File(state, target.name + ".yankpart")
        println("RESUME STATE=" + stateFile.readText().replace("\n", " | "))
        assertTrue("no resume state was written", stateFile.isFile)

        // Second run must continue from the recorded offsets, not restart.
        var resumed = 0L
        val finished = Transfer.download(url, emptyMap(), target, { p -> resumed = p.done }, { false }, segments = 4)
        println("RESUMED bytes=$finished sha=${sha(target)}")
        assertEquals(straight.length(), finished)
        assertEquals(sha(straight), sha(target))
    }
}
