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

    /** Big enough that an interrupt actually lands mid-transfer. */
    private val bigUrl =
        "https://github.com/linuxkiller9000/yank-app/releases/download/v0.4.2/yank-0.4.2-arm64-v8a.apk"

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
    fun urlWithItsOwnRangeParameterStillTransfers() {
        // googlevideo style: the URL carries range=, and our ranged requests have to
        // rewrite it rather than contradict it.
        val target = File("/tmp/yank-range-param.bin")
        target.delete()
        Transfer.stateDir = File("/tmp/yank-transfer-state-range")
        File("/tmp/yank-transfer-state-range").deleteRecursively()
        val bytes = Transfer.download("$bigUrl?range=0-59975337", emptyMap(), target, { }, { false }, segments = 2)
        println("RANGE-PARAM bytes=$bytes")
        assertEquals(59_975_338L, bytes)
        target.delete()
    }

    @Test
    fun cancelStopsAndResumeFinishes() {
        val straight = File("/tmp/yank-straight-big.bin")
        straight.delete()
        Net.download(bigUrl, emptyMap(), straight, { _, _ -> })
        val target = File("/tmp/yank-resume.bin")
        target.delete()
        val state = File("/tmp/yank-transfer-state-resume")
        state.deleteRecursively()
        Transfer.stateDir = state

        // Deterministic cancel: the transfer stops on the 60th cancellation check,
        // which is a few hundred kilobytes in, whatever the network speed is.
        val checks = java.util.concurrent.atomic.AtomicInteger(0)
        val cancelled = runCatching {
            Transfer.download(
                bigUrl, emptyMap(), target,
                { },
                { checks.incrementAndGet() > 60 },
                segments = 4
            )
        }
        // The file is preallocated to its full length, so its size says nothing about
        // progress; the resume state does.
        println("CANCEL threw=${cancelled.exceptionOrNull()?.javaClass?.simpleName} size=${target.length()} of ${straight.length()}")
        assertTrue("the transfer did not stop", cancelled.exceptionOrNull() is Net.Cancelled)

        val stateFile = File(state, target.name + ".yankpart")
        assertTrue("no resume state was written", stateFile.isFile)
        val savedDone = stateFile.readLines().drop(2).filter { it.isNotBlank() }
            .sumOf { it.split("-")[2].toLong() }
        println("RESUME STATE bytes=$savedDone of ${straight.length()}")
        assertTrue("resume state claims nothing downloaded", savedDone > 0)
        assertTrue("the transfer was not actually interrupted", savedDone < straight.length())

        // Second run must continue from those offsets and produce the exact file.
        val finished = Transfer.download(bigUrl, emptyMap(), target, { }, { false }, segments = 4)
        println("RESUMED bytes=$finished sha=${sha(target)}")
        assertEquals(straight.length(), finished)
        assertEquals(sha(straight), sha(target))
    }
}
