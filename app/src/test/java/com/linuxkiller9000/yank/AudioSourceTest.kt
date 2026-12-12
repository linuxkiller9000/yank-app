package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * An audio-only download must not depend on a rewrite, and a rewrite that fails must not
 * throw away a finished file.
 */
class AudioSourceTest {

    private fun audio(url: String, ext: String, codec: String, kbps: Int, hls: Boolean) =
        MediaStream(url, MediaStream.Kind.AUDIO, 0, codec, ext, kbps, null, hls)

    private fun info(vararg streams: MediaStream) =
        MediaInfo("Blanco - Every Little Thing", "", 0, streams.toList(), emptyList(), "yt-dlp")

    @Test
    fun aPlainFileBeatsAPlaylist() {
        val plain = audio("https://cdn/a.m4a", "m4a", "aac", 128, hls = false)
        val playlist = audio("https://cdn/b.m4a", "m4a", "aac", 256, hls = true)
        val chosen = Sources.bestAudioFor(info(playlist, plain))
        assertNotNull(chosen)
        assertEquals("a plain file needs no rewrite, so it wins even at a lower bitrate",
            "https://cdn/a.m4a", chosen!!.url)
    }

    @Test
    fun aPlaylistIsStillBetterThanNothing() {
        val playlist = audio("https://cdn/only.m4a", "m4a", "aac", 256, hls = true)
        assertEquals("https://cdn/only.m4a", Sources.bestAudioFor(info(playlist))?.url)
    }

    @Test
    fun theExtensionComesFromTheBytes() {
        fun head(vararg bytes: Int): File {
            val file = File.createTempFile("yank-audio", ".bin")
            file.writeBytes(ByteArray(32).also { arr ->
                bytes.forEachIndexed { i, b -> arr[i] = b.toByte() }
            })
            return file
        }
        assertEquals("m4a", Media.audioExtOf(head(0, 0, 0, 0x20, 0x66, 0x74, 0x79, 0x70)))
        assertEquals("mp3", Media.audioExtOf(head(0x49, 0x44, 0x33, 0x04)))
        assertEquals("webm", Media.audioExtOf(head(0x1A, 0x45, 0xDF, 0xA3)))
        assertEquals("ogg", Media.audioExtOf(head(0x4F, 0x67, 0x67, 0x53)))
        assertEquals("ts", Media.audioExtOf(head(0x47, 0x40, 0x00)))
        assertNull("an unknown container is not guessed at", Media.audioExtOf(head(0x00, 0x01, 0x02)))
    }
}
