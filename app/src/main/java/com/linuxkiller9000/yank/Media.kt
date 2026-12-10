package com.linuxkiller9000.yank

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import java.io.File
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
