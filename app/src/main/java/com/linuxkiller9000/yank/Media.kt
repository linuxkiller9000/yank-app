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

    fun inspect(file: File, wantVideo: Boolean): Inspection {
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
