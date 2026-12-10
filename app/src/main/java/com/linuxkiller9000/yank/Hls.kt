package com.linuxkiller9000.yank

import java.io.File
import java.net.URL

/**
 * SoundCloud now hands out its audio as an HLS playlist of fragmented MP4 pieces
 * instead of one file. This fetches the playlist, then the init segment and every
 * piece, and appends them in order: the result is a fragmented MP4 that the
 * phone's own muxer then rewrites into a normal, seekable file.
 */
object Hls {

    fun download(
        playlistUrl: String,
        headers: Map<String, String>,
        dest: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
        fetchPiece: ((String, File) -> Long)? = null
    ): File {
        var mediaUrl = playlistUrl
        var text = Net.getOrThrow(playlistUrl, headers, 25000).body

        // A master playlist lists variants; take the first one it offers.
        if (text.contains("#EXT-X-STREAM-INF")) {
            val variant = text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .firstOrNull()
                ?: throw NotAvailable("SoundCloud's playlist listed no audio.")
            mediaUrl = absolute(playlistUrl, variant)
            text = Net.getOrThrow(mediaUrl, headers, 25000).body
        }

        val initUri = Regex("""#EXT-X-MAP:URI="([^"]+)"""")
            .find(text)?.groupValues?.get(1)

        val pieces = mutableListOf<String>()
        initUri?.let { pieces.add(absolute(mediaUrl, it)) }
        text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { pieces.add(absolute(mediaUrl, it)) }

        if (pieces.isEmpty()) throw NotAvailable("SoundCloud's playlist had no audio in it.")

        dest.parentFile?.mkdirs()
        var written = 0L
        val partFile = File(dest.parentFile, dest.name + ".piece")
        dest.outputStream().use { sink ->
            pieces.forEachIndexed { index, piece ->
                if (cancelled()) throw Net.Cancelled()
                if (fetchPiece != null) {
                    partFile.delete()
                    fetchPiece(piece, partFile)
                    partFile.inputStream().use { it.copyTo(sink) }
                    written += partFile.length()
                    partFile.delete()
                } else {
                    written += Net.downloadTo(piece, headers, sink, cancelled = cancelled)
                }
                onProgress((index + 1).toLong(), pieces.size.toLong())
            }
        }
        if (written <= 0) throw NotAvailable("SoundCloud sent an empty audio file.")
        return dest
    }

    private fun absolute(base: String, reference: String): String {
        if (reference.startsWith("http")) return reference
        return runCatching { URL(URL(base), reference).toString() }.getOrDefault(reference)
    }
}
