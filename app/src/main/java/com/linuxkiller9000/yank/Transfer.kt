package com.linuxkiller9000.yank

import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * The transfer backend. One file is cut into ranged segments, the segments are
 * fetched in parallel, and each one writes at its own offset in the file that was
 * allocated up front. Segment offsets are recorded as they advance, so a dropped
 * or cancelled transfer picks up where it stopped instead of starting again.
 *
 * This is the behaviour we wanted from aria2c, written here so nothing foreign has
 * to be unpacked or launched.
 */
object Transfer {

    data class Progress(val done: Long, val total: Long, val speedBps: Long, val segmentsDone: Int, val segmentsTotal: Int)

    private const val MIN_SEGMENTED_BYTES = 512 * 1024L
    private const val CHUNK = 128 * 1024
    private const val SEGMENT_TRIES = 5
    private const val WHOLE_TRIES = 3

    @Volatile
    private var lastFailure: String? = null

    private fun explainHttp(code: Int): String = when (code) {
        403, 401 -> "the video server refused the request ($code) - the link and the request headers must match exactly"
        404 -> "the video server says the file is gone (404) - the link probably expired"
        416 -> "the video server rejected the byte range (416)"
        in 500..599 -> "the video server had a problem ($code)"
        else -> "HTTP $code"
    }

    /** Where resume state lives. Null keeps it in memory only (used by host tests). */
    @Volatile
    var stateDir: File? = null

    fun download(
        url: String,
        headers: Map<String, String>,
        dest: File,
        onProgress: (Progress) -> Unit = {},
        cancelled: () -> Boolean = { false },
        segments: Int = 4
    ): Long {
        dest.parentFile?.mkdirs()
        lastFailure = null
        val probe = probe(url, headers)
        val total = probe.first
        val ranged = probe.second
        if (total <= 0 || !ranged || total < MIN_SEGMENTED_BYTES) {
            // A server that will not do ranges still has to work: one stream, one file.
            return Net.download(url, headers, dest, { done, len -> onProgress(Progress(done, len, 0, 0, 1)) }, cancelled)
        }

        val state = SegmentState.load(stateFile(dest), url, total) ?: SegmentState.fresh(url, total, segments)
        state.save(stateFile(dest))

        val raf = RandomAccessFile(dest, "rw")
        try {
            if (raf.length() != total) raf.setLength(total)
        } finally {
            raf.close()
        }

        var lastDone = 0L
        var lastTick = System.currentTimeMillis()

        fun report() {
            val done = state.doneBytes()
            val now = System.currentTimeMillis()
            val elapsed = now - lastTick
            val speed = if (elapsed >= 400) {
                val bytes = done - lastDone
                lastDone = done
                lastTick = now
                (bytes * 1000 / elapsed)
            } else {
                0L
            }
            onProgress(
                Progress(
                    done = done,
                    total = total,
                    speedBps = speed,
                    segmentsDone = state.parts.count { it.done >= it.length() },
                    segmentsTotal = state.parts.size
                )
            )
        }

        var attempt = 0
        while (attempt < WHOLE_TRIES) {
            attempt++
            val workers = state.parts.filter { it.done < it.length() }.map { part ->
                Thread {
                    fetchSegment(url, headers, dest, part, total, state, cancelled) { report() }
                }.apply { name = "yank-seg-${part.start}"; start() }
            }
            workers.forEach { it.join() }
            if (cancelled()) {
                state.save(stateFile(dest))
                throw Net.Cancelled()
            }
            if (state.complete()) break
            if (attempt < WHOLE_TRIES) {
                Thread.sleep(1000L * attempt)
            }
        }

        state.save(stateFile(dest))
        report()
        if (!state.complete() && state.doneBytes() == 0L) {
            // Some CDNs refuse the parallel ranged form outright. One plain stream
            // is slower but it is the shape that always works.
            onProgress(Progress(0, total, 0, 0, 1))
            return Net.download(
                rangedUrl(url, 0, total - 1),
                headers,
                dest,
                { done, len -> onProgress(Progress(done, len, 0, 0, 1)) },
                cancelled
            )
        }
        if (!state.complete()) {
            val reason = lastFailure ?: "the server refused the request"
            throw java.io.IOException("Stopped at ${state.doneBytes()} of $total bytes: $reason")
        }
        stateFile(dest)?.delete()
        if (dest.length() != total) {
            throw java.io.IOException("The file is ${dest.length()} bytes but the server said $total")
        }
        return total
    }

    /** (total bytes or -1, whether ranges are honoured) */
    /**
     * googlevideo URLs carry their own `range=` query parameter and refuse a
     * request whose Range header does not match it. Every ranged request therefore
     * rewrites the parameter to the same bytes it asks for.
     */
    private fun rangedUrl(url: String, from: Long, to: Long): String {
        if (!url.contains("range=")) return url
        return url.replace(Regex("""([?&])range=\d*-\d*"""), "$1range=$from-$to")
    }

    private fun probe(url: String, headers: Map<String, String>): Pair<Long, Boolean> {
        return runCatching {
            val connection = URL(rangedUrl(url, 0, 0)).openConnection() as HttpURLConnection
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.instanceFollowRedirects = true
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.setRequestProperty("Range", "bytes=0-0")
            val code = connection.responseCode
            val range = connection.getHeaderField("Content-Range")
            val length = connection.contentLengthLong
            connection.disconnect()
            when {
                code == 206 && range != null && range.contains('/') ->
                    range.substringAfterLast('/').trim().toLongOrNull()?.let { it to true } ?: (length to false)
                code in 200..299 && length > 0 -> length to false
                else -> -1L to false
            }
        }.getOrDefault(-1L to false)
    }

    private fun fetchSegment(
        url: String,
        headers: Map<String, String>,
        dest: File,
        part: Segment,
        total: Long,
        state: SegmentState,
        cancelled: () -> Boolean,
        onTick: () -> Unit
    ) {
        var tries = 0
        while (part.done < part.length()) {
            if (cancelled()) return
            tries++
            try {
                val from = part.start + part.done
                val connection = URL(rangedUrl(url, from, part.end)).openConnection() as HttpURLConnection
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.instanceFollowRedirects = true
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                connection.setRequestProperty("Range", "bytes=$from-${part.end}")
                val code = connection.responseCode
                if (code != 206) {
                    connection.disconnect()
                    throw java.io.IOException(explainHttp(code))
                }
                val raf = RandomAccessFile(dest, "rw")
                try {
                    raf.seek(from)
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(CHUNK)
                        while (true) {
                            if (cancelled()) return
                            val read = input.read(buffer)
                            if (read < 0) break
                            val room = part.length() - part.done
                            val write = minOf(read.toLong(), room).toInt()
                            if (write <= 0) break
                            raf.write(buffer, 0, write)
                            synchronized(state) { part.done += write }
                            state.saveThrottled(stateFile(dest))
                            onTick()
                        }
                    }
                } finally {
                    runCatching { raf.close() }
                    connection.disconnect()
                }
            } catch (t: Throwable) {
                if (t is Net.Cancelled) return
                lastFailure = t.message ?: t.javaClass.simpleName
                if (tries >= SEGMENT_TRIES) return
                Thread.sleep(500L * tries)
            }
        }
    }

    private fun stateFile(dest: File): File? {
        val dir = stateDir ?: return null
        dir.mkdirs()
        return File(dir, dest.name + ".yankpart")
    }

    private class Segment(val start: Long, val end: Long) {
        var done: Long = 0
        fun length(): Long = end - start + 1
    }

    private class SegmentState(val url: String, val total: Long, val parts: List<Segment>) {
        private var lastSave = 0L

        fun doneBytes(): Long = synchronized(this) { parts.sumOf { it.done } }
        fun complete(): Boolean = synchronized(this) { parts.all { it.done >= it.length() } }

        fun save(file: File?) {
            if (file == null) return
            synchronized(this) {
                val text = buildString {
                    append(url).append('\n')
                    append(total).append('\n')
                    parts.forEach { append("${it.start}-${it.end}-${it.done}\n") }
                }
                runCatching { file.writeText(text) }
                lastSave = System.currentTimeMillis()
            }
        }

        /** Writing the state on every chunk would cost more than the transfer. */
        fun saveThrottled(file: File?) {
            if (file == null) return
            val now = System.currentTimeMillis()
            if (now - lastSave < 500) return
            save(file)
        }

        companion object {
            fun fresh(url: String, total: Long, segments: Int): SegmentState {
                val count = segments.coerceIn(1, 8)
                val size = (total + count - 1) / count
                val parts = mutableListOf<Segment>()
                var start = 0L
                while (start < total) {
                    val end = minOf(start + size - 1, total - 1)
                    parts.add(Segment(start, end))
                    start = end + 1
                }
                return SegmentState(url, total, parts)
            }

            fun load(file: File?, url: String, total: Long): SegmentState? {
                if (file == null || !file.isFile) return null
                return runCatching {
                    val lines = file.readLines()
                    if (lines.size < 3) return null
                    if (lines[0] != url) return null
                    if (lines[1].toLong() != total) return null
                    val parts = lines.drop(2).filter { it.isNotBlank() }.map { line ->
                        val bits = line.split("-")
                        val part = Segment(bits[0].toLong(), bits[1].toLong())
                        part.done = bits[2].toLong().coerceIn(0, part.length())
                        part
                    }
                    if (parts.isEmpty()) return null
                    SegmentState(url, total, parts)
                }.getOrNull()
            }
        }
    }
}
