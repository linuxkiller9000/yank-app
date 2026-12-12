package com.linuxkiller9000.yank

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

object Media {

    /**
     * Android will not let an app drop a file at an arbitrary path, so a finished
     * download is written into the app's own scratch folder by yt-dlp and then
     * published into the shared library through MediaStore, under the folder the
     * user picked (Music/Yank, Movies/Yank, Download/Yank).
     */
    fun publish(context: Context, file: File, video: Boolean, folder: String): Uri? {
        val resolver = context.contentResolver
        val collection = if (video) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val mime = mimeFor(file.name)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        val written = runCatching {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
        }.getOrDefault(false)
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        runCatching { resolver.update(uri, values, null, null) }
        return uri
    }

    /**
     * A subtitle file next to the video, in the same folder. Android has no
     * muxer-side subtitle track we can write, so it stays a separate file and the
     * row says so.
     */
    fun publishText(context: Context, file: File, folder: String): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(file.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        val written = runCatching {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
        }.getOrDefault(false)
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        runCatching { resolver.update(uri, values, null, null) }
        return uri
    }

    /**
     * The phone's own decoder is the judge: if it cannot read a duration and a
     * video track out of the file, the file is not worth publishing, whatever
     * yt-dlp thought. This is what stops a still-frame video reaching the gallery.
     */
    data class Inspection(val ok: Boolean, val reason: String, val durationMs: Long, val width: Int, val height: Int)

    /**
     * The container's own arithmetic, checked against the file's length.
     *
     * A player reads the index and then the media; if the file stops before the end of a
     * section it announces, the picture shows and then stalls, which looks like a
     * download that worked. This walks the top-level boxes and says exactly where the
     * file ran out, so a truncated download is a failure with a reason instead of a file
     * in the gallery that will not play.
     */
    fun containerProblem(file: File): String? {
        val length = file.length()
        if (length <= 0L) return "The file is empty."
        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                // Not every file is an MP4. A WebM, an Ogg, an MP3, a FLAC or a transport
                // stream is perfectly good media and the box walk below would call all of
                // them "not a media file at all", because their bytes at offset 4 are not
                // box names. So the container is named from its own signature first, and
                // only an MP4 gets walked.
                val head = ByteArray(16)
                val read = raf.read(head)
                if (read < 12) return "The file is only $read bytes, which is not a media file."
                when (val container = sniffContainer(head)) {
                    "mp4" -> Unit
                    null -> return "The download is not a media file at all (it starts with \"${printableHead(head)}\")."
                    else -> return null
                }
                var offset = 0L
                var boxes = 0
                while (offset + 8 <= length) {
                    raf.seek(offset)
                    val header = ByteArray(8)
                    raf.readFully(header)
                    val type = String(header, 4, 4, Charsets.ISO_8859_1)
                    if (type.any { it.code < 0x20 || it.code > 0x7E }) {
                        return "The file looks like an MP4 but its structure breaks at byte $offset."
                    }
                    var size = ((header[0].toLong() and 0xFF) shl 24) or
                        ((header[1].toLong() and 0xFF) shl 16) or
                        ((header[2].toLong() and 0xFF) shl 8) or
                        (header[3].toLong() and 0xFF)
                    var headerSize = 8L
                    if (size == 1L) {
                        val big = ByteArray(8)
                        raf.readFully(big)
                        size = 0L
                        for (byte in big) size = (size shl 8) or (byte.toLong() and 0xFF)
                        headerSize = 16L
                    } else if (size == 0L) {
                        // "To the end of the file" is legal for the last box.
                        size = length - offset
                    }
                    if (size < headerSize) return "The file's structure is broken at byte $offset."
                    if (offset + size > length) {
                        return "The file stops early: $length bytes, but its '$type' section runs to ${offset + size}."
                    }
                    offset += size
                    boxes++
                }
                if (boxes == 0) return "The file has no readable structure."
                null
            }
        } catch (t: Throwable) {
            "The file could not be read back: ${t.message ?: "unknown error"}."
        }
    }

    /**
     * What the first bytes say the file is. This exists so a container this phone can play
     * is never reported as "not a media file" just because it is not an MP4.
     */
    internal fun sniffContainer(head: ByteArray): String? {
        if (head.size < 12) return null
        fun byte(at: Int) = head[at].toInt() and 0xFF
        fun text(at: Int, len: Int) = String(head, at, len, Charsets.ISO_8859_1)
        return when {
            text(4, 4) == "ftyp" -> "mp4"
            byte(0) == 0x1A && byte(1) == 0x45 && byte(2) == 0xDF && byte(3) == 0xA3 -> "webm"
            text(0, 4) == "OggS" -> "ogg"
            text(0, 4) == "fLaC" -> "flac"
            text(0, 4) == "RIFF" -> "riff"
            text(0, 3) == "ID3" -> "mp3"
            byte(0) == 0xFF && (byte(1) and 0xE0) == 0xE0 -> "mp3"
            byte(0) == 0x47 -> "ts"
            else -> null
        }
    }

    /** The first bytes as text, so the message says what actually arrived. */
    internal fun printableHead(head: ByteArray): String {
        val text = String(head, 0, minOf(8, head.size), Charsets.ISO_8859_1)
        return text.map { if (it.code in 0x20..0x7E) it else '.' }.joinToString("")
    }

    fun inspect(file: File, wantVideo: Boolean): Inspection {
        containerProblem(file)?.let { problem ->
            return Inspection(false, problem, 0L, 0, 0)
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val hasVideo = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            when {
                duration <= 0L -> Inspection(
                    false,
                    "The file has no readable duration, so this phone cannot play it. Try another quality.",
                    duration, width, height
                )
                wantVideo && (!hasVideo || width <= 0) -> Inspection(
                    false,
                    "The file has no video track this phone can read. Try another quality.",
                    duration, width, height
                )
                else -> Inspection(true, "", duration, width, height)
            }
        } catch (t: Throwable) {
            Inspection(false, "This phone could not read the file it just downloaded. Try another quality.", 0, 0, 0)
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Renames files this app already wrote with an escaped or mark-ridden title.
     *
     * Only our own folders are touched, only files whose names carry the escape patterns
     * or the invisible characters, and only the name changes: the media is fine. A file
     * whose new name equals the old one is left alone.
     */
    fun repairNames(context: Context): Int {
        val resolver = context.contentResolver
        val folders = listOf("Movies/Yank", "Music/Yank", "Download/Yank")
        var renamed = 0
        folders.forEach { folder ->
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH)
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("$folder%")
            val cursor = runCatching { resolver.query(collection, projection, selection, args, null) }.getOrNull() ?: return@forEach
            cursor.use { rows ->
                val idColumn = rows.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameColumn = rows.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (rows.moveToNext()) {
                    val id = rows.getLong(idColumn)
                    val name = rows.getString(nameColumn) ?: continue
                    val looksBroken = name.contains("&amp;") || name.contains("&#") ||
                        name.any { it.code in 0x200B..0x200F || it.code in 0x202A..0x202E || it.code == 0x200D || it.code == 0xFE0F }
                    if (!looksBroken) continue
                    val ext = name.substringAfterLast('.', "")
                    val stem = if (ext.isBlank()) name else name.dropLast(ext.length + 1)
                    val fixed = Native.safeName(stem) + if (ext.isBlank()) "" else "." + ext
                    if (fixed == name) continue
                    val uri = android.content.ContentUris.withAppendedId(collection, id)
                    // MediaStore does the rename on disk for us, and doing it through the
                    // pending flag keeps the file and the row in step: if this fails, the
                    // entry is left exactly as it was rather than pointing at a name that
                    // is not there.
                    val renamedOnDisk = runCatching {
                        resolver.update(uri, ContentValues().apply {
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }, null, null)
                        val changed = resolver.update(uri, ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, fixed)
                        }, null, null)
                        resolver.update(uri, ContentValues().apply {
                            put(MediaStore.MediaColumns.IS_PENDING, 0)
                        }, null, null)
                        changed > 0
                    }.getOrDefault(false)
                    if (renamedOnDisk) renamed++
                }
            }
        }
        return renamed
    }

    /** What a downloaded picture actually is, read from its first bytes, not guessed. */
    fun imageType(file: File): String? {
        if (file.length() < 12) return null
        val head = ByteArray(12)
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { it.readFully(head) }
            val jpg = (head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xFF) == 0xD8
            val png = (head[0].toInt() and 0xFF) == 0x89 && head[1].toInt() == 0x50 &&
                head[2].toInt() == 0x4E && head[3].toInt() == 0x47
            val webp = String(head, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
                String(head, 8, 4, Charsets.ISO_8859_1) == "WEBP"
            val gif = String(head, 0, 3, Charsets.ISO_8859_1) == "GIF"
            when {
                jpg -> "jpg"
                png -> "png"
                webp -> "webp"
                gif -> "gif"
                else -> null
            }
        }.getOrNull()
    }

    /** A picture goes to the gallery's own place, not to Movies or Music. */
    fun publishImage(context: Context, file: File, folder: String = "Pictures/Yank"): Uri? {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(file.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        val written = runCatching {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
        }.getOrDefault(false)
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        runCatching { resolver.update(uri, values, null, null) }
        return uri
    }

    /**
     * What a file actually is, from its first bytes, for the case where a rewrite failed
     * and the download itself is all we have. Null when it is a container this phone has
     * no business saving under a name it will not open.
     */
    fun audioExtOf(file: File): String? = runCatching {
        file.inputStream().use { stream ->
            val head = ByteArray(16)
            val read = stream.read(head)
            if (read < 12) return null
            when {
                String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "m4a"
                head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() -> "mp3"
                head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0 -> "mp3"
                String(head, 0, 4, Charsets.ISO_8859_1) == "OggS" -> "ogg"
                head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> "webm"
                head[0] == 0x47.toByte() -> "ts"
                else -> null
            }
        }
    }.getOrNull()

    fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "opus" -> "audio/opus"
        "flac" -> "audio/flac"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        else -> "application/octet-stream"
    }

    /**
     * The sound out of a file that carries a picture too.
     *
     * MediaExtractor hands over the encoded audio samples and MediaMuxer writes them
     * into a container of their own; nothing is decoded and nothing is re-encoded, so
     * this is a demux rather than a transcode. It is the framework's own code, which is
     * why it costs the APK nothing and works on sites whose only file is a video with
     * the sound inside it.
     *
     * Returns the extension of what it wrote ("m4a" for AAC and MP3, "webm" for Opus
     * and Vorbis), or null when the file has no audio track at all.
     */
    fun stripAudio(input: File, output: File): String? {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        return try {
            extractor.setDataSource(input.absolutePath)
            var track = -1
            var mime = ""
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val candidate = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (candidate.startsWith("audio/")) {
                    track = i
                    mime = candidate
                    break
                }
            }
            if (track < 0) return null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val webm = mime.contains("opus", true) || mime.contains("vorbis", true)
            muxer = MediaMuxer(
                output.absolutePath,
                if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            val outTrack = muxer.addTrack(format)
            muxer.start()
            started = true
            val buffer = ByteBuffer.allocateDirect(256 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime
                info.flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                muxer.writeSampleData(outTrack, buffer, info)
                if (!extractor.advance()) break
            }
            muxer.stop()
            started = false
            if (webm) "webm" else "m4a"
        } catch (t: Throwable) {
            null
        } finally {
            if (started) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            if (output.length() == 0L) output.delete()
        }
    }

    /** How long a file runs, in seconds, or 0 when it cannot be read. */
    fun durationSeconds(file: File): Double = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            ms / 1000.0
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrDefault(0.0)

    fun humanSize(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format("%.1f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format("%.1f MB", bytes / 1_000_000.0)
        bytes >= 1_000L -> String.format("%.0f KB", bytes / 1_000.0)
        else -> "$bytes B"
    }
}

/** Listeners that want to redraw when a queue item changes. */
object EngineBus {
    val listeners = CopyOnWriteArrayList<() -> Unit>()
}
