package com.linuxkiller9000.yank

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * The whole network layer. Plain HttpURLConnection, so it behaves the same on a
 * phone as it does in a host test, and nothing has to be unpacked or launched to
 * use it.
 */
object Net {

    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    class Cancelled : Exception("Cancelled")

    class Reply(
        val code: Int,
        val body: String,
        val url: String,
        val headers: Map<String, List<String>>
    ) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    }

    private fun open(url: String, headers: Map<String, String>, timeoutMs: Int): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.setRequestProperty("User-Agent", DESKTOP_UA)
        connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return connection
    }

    private fun readBody(connection: HttpURLConnection): String {
        val raw = connection.inputStream
        val stream = if (connection.getHeaderField("Content-Encoding")?.contains("gzip") == true) {
            GZIPInputStream(raw)
        } else {
            raw
        }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    /** Any method, with the response headers kept. Used by the extractor's downloader. */
    fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        timeoutMs: Int = 20000
    ): Reply {
        var current = url
        var hops = 0
        while (true) {
            val connection = open(current, headers, timeoutMs)
            connection.requestMethod = method
            if (body != null && method != "GET" && method != "HEAD") {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            if (code in 300..399 && hops < 5) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location == null) return Reply(code, "", current, emptyMap())
                current = if (location.startsWith("http")) {
                    location
                } else {
                    URL(URL(current), location).toString()
                }
                hops++
                continue
            }
            val headerMap = connection.headerFields
                .filterKeys { it != null }
                .mapValues { it.value ?: emptyList() }
            val text = when {
                code in 200..299 -> readBody(connection)
                else -> runCatching { connection.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
            }
            val finalUrl = connection.url.toString()
            connection.disconnect()
            return Reply(code, text, finalUrl, headerMap)
        }
    }

    fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 20000): Reply =
        request("GET", url, headers, null, timeoutMs)

    fun getOrThrow(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 20000): Reply {
        val reply = get(url, headers, timeoutMs)
        if (reply.code !in 200..299) throw IOException("HTTP ${reply.code}")
        return reply
    }

    /**
     * Streams a URL to a file and reports bytes as they land, so the row can show
     * a real percentage instead of a spinner.
     */
    fun download(
        url: String,
        headers: Map<String, String>,
        dest: File,
        onProgress: (Long, Long) -> Unit,
        cancelled: () -> Boolean = { false }
    ): Long {
        dest.parentFile?.mkdirs()
        val total = dest.outputStream().use { out ->
            downloadTo(url, headers, out, onProgress, cancelled)
        }
        if (total == 0L) throw IOException("The server sent an empty file")
        return total
    }

    /** The same transfer, written into a stream: HLS pieces are appended to one file. */
    fun downloadTo(
        url: String,
        headers: Map<String, String>,
        sink: java.io.OutputStream,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false }
    ): Long {
        var current = url
        var hops = 0
        while (true) {
            val merged = LinkedHashMap<String, String>()
            merged.putAll(headers)
            // googlevideo and several CDNs want a range request; without it some
            // of them answer 403 or hand back a truncated body.
            if (merged.keys.none { it.equals("Range", ignoreCase = true) }) {
                merged["Range"] = "bytes=0-"
            }
            val connection = open(current, merged, 30000)
            val code = connection.responseCode
            if (code in 300..399 && hops < 5) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location == null) throw IOException("HTTP $code")
                current = if (location.startsWith("http")) {
                    location
                } else {
                    URL(URL(current), location).toString()
                }
                hops++
                continue
            }
            if (code !in 200..299) {
                val message = runCatching {
                    connection.errorStream?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
                connection.disconnect()
                throw IOException("HTTP $code" + (message?.take(180)?.let { ": $it" } ?: ""))
            }
            val total = connection.contentLengthLong
            var read = 0L
            try {
                connection.inputStream.use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        if (cancelled()) throw Cancelled()
                        val count = input.read(buffer)
                        if (count < 0) break
                        sink.write(buffer, 0, count)
                        read += count
                        onProgress(read, if (total > 0) total else -1L)
                    }
                    sink.flush()
                }
            } finally {
                connection.disconnect()
            }
            return read
        }
    }

    /** A Content-Length without downloading: the format sheet uses it for real sizes. */
    fun sizeOf(url: String, headers: Map<String, String> = emptyMap()): Long? {
        return runCatching {
            val connection = open(url, headers + ("Range" to "bytes=0-0"), 12000)
            val code = connection.responseCode
            val range = connection.getHeaderField("Content-Range")
            val length = connection.contentLengthLong
            connection.disconnect()
            when {
                code !in 200..299 -> null
                range != null && range.contains('/') -> range.substringAfterLast('/').trim().toLongOrNull()
                length > 0 -> length
                else -> null
            }
        }.getOrNull()
    }
}
