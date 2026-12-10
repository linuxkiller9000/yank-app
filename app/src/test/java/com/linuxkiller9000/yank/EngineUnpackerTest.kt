package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EngineUnpackerTest {

    private fun zipOf(target: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(target.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    /** The pack shape the app downloads: two nested archives and a script. */
    private fun syntheticPack(dir: File): File {
        val python = File(dir, "python.zip")
        zipOf(
            python,
            mapOf(
                "usr/lib/libpython3.12.so" to ByteArray(4096) { 1 },
                "usr/lib/python3.12/os.py" to ByteArray(512) { 2 }
            )
        )
        val ffmpeg = File(dir, "ffmpeg.zip")
        zipOf(
            ffmpeg,
            mapOf(
                "usr/lib/libavcodec.so" to ByteArray(8192) { 3 },
                "usr/lib/libavformat.so" to ByteArray(1024) { 4 }
            )
        )
        val ytdlp = File(dir, "yt-dlp")
        ytdlp.writeBytes(ByteArray(3000) { 5 })

        val pack = File(dir, "engine-test.zip")
        zipOf(
            pack,
            mapOf(
                "python.zip" to python.readBytes(),
                "ffmpeg.zip" to ffmpeg.readBytes(),
                "yt-dlp" to ytdlp.readBytes()
            )
        )
        return pack
    }

    @Test
    fun `every member is unpacked, not just the first`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "yank-unpack-test-${System.nanoTime()}")
        dir.mkdirs()
        val pack = syntheticPack(dir)
        val into = File(dir, "engine")

        val result = EngineUnpacker.unpack(pack, into, File(dir, "scratch"))

        assertTrue("python dir", File(result.python, "usr/lib/python3.12/os.py").isFile)
        assertTrue("ffmpeg dir", File(result.ffmpeg, "usr/lib/libavcodec.so").isFile)
        assertEquals(8192L, File(result.ffmpeg, "usr/lib/libavcodec.so").length())
        assertTrue("yt-dlp script", result.ytdlp.isFile)
        assertEquals(3000L, result.ytdlp.length())
        assertTrue("yt-dlp is executable", result.ytdlp.canExecute())
        dir.deleteRecursively()
    }

    /**
     * Runs against the real published pack when its path is given, so the file we
     * actually ship is unpacked once in a test rather than first on a phone.
     */
    @Test
    fun `the real engine pack unpacks`() {
        val path = System.getenv("YANK_ENGINE_PACK") ?: return
        val pack = File(path)
        if (!pack.isFile) return
        val dir = File(System.getProperty("java.io.tmpdir"), "yank-real-pack-${System.nanoTime()}")
        dir.mkdirs()
        val result = EngineUnpacker.unpack(pack, File(dir, "engine"), File(dir, "scratch"))

        assertTrue(File(result.python, "usr/lib").isDirectory)
        assertTrue(File(result.ffmpeg, "usr/lib").isDirectory)
        // The layout that matters is the one CPython computes from PYTHONHOME:
        // <home>/lib/python3.12/encodings must exist, or the interpreter dies
        // with "No module named 'encodings'" before any download starts.
        val home = Runner.pythonHomeFor(File(dir, "engine"))
        assertTrue("PYTHONHOME/lib/python3.12/encodings/__init__.py", File(home, "lib/python3.12/encodings/__init__.py").isFile)
        assertTrue("PYTHONHOME/lib/python3.12/os.py", File(home, "lib/python3.12/os.py").isFile)
        assertTrue("PYTHONHOME/lib/python3.12/codecs.py", File(home, "lib/python3.12/codecs.py").isFile)
        assertTrue(result.ytdlp.length() > 1_000_000L)
        assertTrue(
            File(result.ffmpeg, "usr/lib").listFiles()?.any { it.name.startsWith("libavcodec") } == true
        )
        // Every shared library in the shipped pack must be a real ELF file after
        // unpacking. A leftover text stub is exactly what broke the interpreter on
        // the device: the linker silently failed and zlib never loaded.
        val libs = listOf(result.python, result.ffmpeg)
            .flatMap { tree -> tree.walkTopDown().filter { it.isFile && it.name.contains(".so") }.toList() }
        val stubs = libs.filter { file ->
            file.length() < 200L || runCatching { file.inputStream().use { it -> it.read() != 0x7f } }.getOrDefault(true)
        }
        assertTrue("libraries still stubs after unpack: ${stubs.map { it.name }}", stubs.isEmpty())

        println(
            "REAL PACK ${pack.name}: python files=${result.python.walkTopDown().count()}, " +
                "ffmpeg files=${result.ffmpeg.walkTopDown().count()}, yt-dlp bytes=${result.ytdlp.length()}"
        )
        dir.deleteRecursively()
    }

    /**
     * The pack stores symlinks as text: usr/lib/libz.so is a file containing
     * "libz.so.1.3.1". Left alone, the linker cannot find libz.so.1, CPython's zlib
     * module fails to load, zipimport cannot decompress and the engine never starts.
     */
    @Test
    fun `symlinks stored as text are replaced by the real library`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "yank-stubs-${System.nanoTime()}")
        val lib = File(dir, "usr/lib").apply { mkdirs() }
        File(lib, "libz.so.1.3.1").writeBytes(ByteArray(4096) { 7 })
        File(lib, "libz.so.1").writeText("libz.so.1.3.1")
        File(lib, "libz.so").writeText("libz.so.1.3.1")
        File(lib, "libc.so").writeText("libc.so.6")
        EngineUnpacker.resolveLinkStubs(dir)
        assertEquals(4096L, File(lib, "libz.so.1").length())
        assertEquals(4096L, File(lib, "libz.so").length())
        // A link to something that is not in the pack is left as it was.
        assertEquals("libc.so.6", File(lib, "libc.so").readText().trim())
        dir.deleteRecursively()
    }
}
