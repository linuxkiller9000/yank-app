package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Runs against the real published pair when the paths are supplied, so the delta
 * format is proven on the same files a phone will see, not on a toy example.
 */
class PatcherTest {

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun realPatchRebuildsThePublishedApk() {
        val oldPath = System.getenv("YANK_PATCH_OLD")
        val newPath = System.getenv("YANK_PATCH_NEW")
        val patchPath = System.getenv("YANK_PATCH_FILE")
        if (oldPath == null || newPath == null || patchPath == null) {
            println("PatcherTest skipped: set YANK_PATCH_OLD, YANK_PATCH_NEW and YANK_PATCH_FILE to run it.")
            return
        }
        val old = File(oldPath)
        val expected = File(newPath)
        val patch = File(patchPath)
        val out = File.createTempFile("yank-patch", ".apk").also { it.delete() }

        val result = Patcher.apply(old, patch, out)
        assertEquals(expected.length(), result.bytes)
        assertEquals(expected.length(), out.length())
        assertEquals(sha256(expected), sha256(out))
        out.delete()

        val ratio = patch.length().toDouble() / expected.length().toDouble()
        println("patch ${patch.length()} bytes = ${"%.1f".format(ratio * 100)}% of ${expected.length()} bytes")
    }

    @Test
    fun aTruncatedPatchIsRefused() {
        val patchPath = System.getenv("YANK_PATCH_FILE")
        val oldPath = System.getenv("YANK_PATCH_OLD")
        if (patchPath == null || oldPath == null) return
        val whole = File(patchPath).readBytes()
        val broken = File.createTempFile("yank-broken", ".patch")
        broken.writeBytes(whole.copyOf(whole.size / 2))
        val out = File.createTempFile("yank-broken", ".apk")
        try {
            Patcher.apply(File(oldPath), broken, out)
            fail("a truncated patch was accepted")
        } catch (expected: Patcher.PatchException) {
            assertTrue(expected.message!!.isNotBlank())
        } finally {
            broken.delete()
            out.delete()
        }
    }
}
