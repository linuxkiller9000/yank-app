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
                        python = dir
                    }
                    "ffmpeg.zip" -> {
                        val dir = File(into, "ffmpeg")
                        dir.deleteRecursively()
                        dir.mkdirs()
                        unzipInto(staged, dir)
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
}
