package com.linuxkiller9000.yank

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The pack is read from nativeLibraryDir, which lives inside the installed APK and
 * cannot be written. Writing the unpack scratch next to it failed on a real phone
 * with ENOENT. These pin the two roles apart: nativeLibraryDir is a read source and
 * an exec target only, everything written goes under the app's own data.
 */
@RunWith(RobolectricTestRunner::class)
class EnginePathsTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyWriteTargetIsInsideAppData() {
        val context = context()
        val native = context.applicationInfo?.nativeLibraryDir.orEmpty()
        val scratch = EnginePack.scratchDir(context)
        val engine = EnginePack.root(context)
        val cache = context.cacheDir.absolutePath

        assertTrue("scratch under cache", scratch.absolutePath.startsWith(cache))
        assertFalse("scratch is not in nativeLibraryDir", native.isNotBlank() && scratch.absolutePath.startsWith(native))
        assertFalse("engine is not in nativeLibraryDir", native.isNotBlank() && engine.absolutePath.startsWith(native))

        // Actually writable, not just a path that looks right.
        scratch.mkdirs()
        val probe = File(scratch, "probe.txt")
        probe.writeText("ok")
        assertTrue(probe.isFile)
        probe.delete()
    }

    @Test
    fun unpackingWorksWhenThePackSitsInAReadOnlyFolder() {
        val dir = File(System.getProperty("java.io.tmpdir"), "yank-ro-${System.nanoTime()}")
        val readOnly = File(dir, "lib").apply { mkdirs() }
        val pack = File(readOnly, "libenginepack.so")
        fun nested(entries: Map<String, ByteArray>): ByteArray {
            val bytes = java.io.ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                entries.forEach { (name, data) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
            return bytes.toByteArray()
        }
        val pythonZip = nested(
            mapOf(
                "usr/lib/python3.12/encodings/__init__.py" to ByteArray(64) { 2 },
                "usr/lib/python3.12/os.py" to ByteArray(64) { 3 }
            )
        )
        val ffmpegZip = nested(mapOf("usr/lib/libavcodec.so" to ByteArray(4096) { 4 }))
        ZipOutputStream(pack.outputStream()).use { zip ->
            for ((name, data) in listOf("python.zip" to pythonZip, "ffmpeg.zip" to ffmpegZip)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("yt-dlp"))
            zip.write(ByteArray(2000) { 1 })
            zip.closeEntry()
        }
        readOnly.setWritable(false, false)
        try {
            val into = File(dir, "engine")
            val scratch = File(dir, "scratch")
            val result = EngineUnpacker.unpack(pack, into, scratch)
            assertTrue("yt-dlp unpacked from a read-only pack folder", result.ytdlp.isFile)
        } finally {
            readOnly.setWritable(true, false)
            dir.deleteRecursively()
        }
    }
}
