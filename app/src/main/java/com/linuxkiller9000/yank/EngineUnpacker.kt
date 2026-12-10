package com.linuxkiller9000.yank

import java.io.File
import java.util.zip.ZipInputStream

/**
 * Unpacks the media engine pack. Pure file work, no Android types, so it can be
 * tested on the JVM.
 *
 * The pack holds three members: python.zip, ffmpeg.zip and yt-dlp. A nested
 * archive must never be read straight off the outer stream: a ZipInputStream
 * wrapped around another one closes the outer stream when it closes, and the
 * outer stream cannot tell where an inner archive ends anyway. So each member is
 * copied out to a scratch file first, and only then unzipped.
 */
object EngineUnpacker {

    class Unpacked(val python: File, val ffmpeg: File, val ytdlp: File)

    fun unpack(pack: File, into: File, scratch: File): Unpacked {
        into.mkdirs()
        scratch.mkdirs()
        var python: File? = null
        var ffmpeg: File? = null
        var ytdlp: File? = null

        ZipInputStream(pack.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.getNextEntry() ?: break
                if (entry.isDirectory) continue
                val name = entry.name.substringAfterLast('/')
                val staged = File(scratch, "member-$name")
                staged.outputStream().use { out -> zip.copyTo(out, 128 * 1024) }
                when (name) {
                    "python.zip" -> {
                        val dir = File(into, "python")
                        dir.deleteRecursively()
                        dir.mkdirs()
                        unzipInto(staged, dir)
                        resolveLinkStubs(dir)
                        python = dir
                    }
                    "ffmpeg.zip" -> {
                        val dir = File(into, "ffmpeg")
                        dir.deleteRecursively()
                        dir.mkdirs()
                        unzipInto(staged, dir)
                        resolveLinkStubs(dir)
                        ffmpeg = dir
                    }
                    "yt-dlp" -> {
                        val file = File(into, "yt-dlp")
                        staged.copyTo(file, overwrite = true)
                        file.setExecutable(true)
                        ytdlp = file
                    }
                }
                staged.delete()
                zip.closeEntry()
            }
        }

        return Unpacked(
            python = python ?: throw IllegalStateException("the pack has no python.zip"),
            ffmpeg = ffmpeg ?: throw IllegalStateException("the pack has no ffmpeg.zip"),
            ytdlp = ytdlp ?: throw IllegalStateException("the pack has no yt-dlp")
        )
    }

    private fun unzipInto(archive: File, into: File) {
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.getNextEntry() ?: break
                if (entry.isDirectory) continue
                val file = File(into, entry.name)
                file.parentFile?.mkdirs()
                file.outputStream().use { out -> zip.copyTo(out, 128 * 1024) }
                zip.closeEntry()
            }
        }
    }

    /**
     * The pack was built from a Linux tree whose symlinks became plain text files:
     * usr/lib/libz.so is a 13-byte file containing "libz.so.1.3.1", not a library.
     * The dynamic linker then cannot find libz.so.1, so CPython's own zlib module
     * fails to load, zipimport cannot decompress, and the interpreter dies before
     * it can read yt-dlp. Anything that is really a link is replaced with a copy
     * of the file it names.
     */
    internal fun resolveLinkStubs(dir: File) {
        // Links can point at other links (libncursesw.so -> libncursesw.so.6 ->
        // libncursesw.so.6.5), and some point into a subdirectory (libv4l/...), so
        // this repeats until nothing changes.
        val bareName = Regex("^[A-Za-z0-9._+/-]{1,160}$")
        repeat(5) {
            var changed = false
            val files = dir.walkTopDown().filter { it.isFile && it.length() in 1..200 }.toList()
            for (file in files) {
                val text = runCatching { file.readText().trim() }.getOrNull() ?: continue
                if (!bareName.matches(text) || text.startsWith("/") || text.contains("..")) continue
                val target = File(file.parentFile, text)
                if (target == file || !target.isFile || target.length() <= 200) continue
                runCatching {
                    file.delete()
                    target.copyTo(file, overwrite = true)
                    changed = true
                }
            }
            if (!changed) return
        }
    }

}
