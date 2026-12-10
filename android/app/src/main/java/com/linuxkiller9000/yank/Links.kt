package com.linuxkiller9000.yank

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object Links {

    private val urlRegex = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** Pull every http(s) link out of pasted text, one or many per line. */
    fun extract(text: String): List<String> =
        urlRegex.findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ')', ']', '"', '\'') }
            .filter { it.length > 8 }
            .distinct()
            .toList()

    fun host(url: String): String =
        runCatching { URL(url).host.lowercase().removePrefix("www.") }.getOrDefault("")

    fun isYouTube(url: String): Boolean {
        val h = host(url)
        return h == "youtu.be" || h == "youtube.com" || h.endsWith(".youtube.com")
    }

    fun isSpotify(url: String): Boolean {
        val h = host(url)
        return h == "spotify.com" || h.endsWith(".spotify.com")
    }

    /** The label shown on a queued row: which service a link belongs to. */
    fun serviceLabel(url: String): String = when {
        isYouTube(url) -> "YouTube"
        isSpotify(url) -> "Spotify"
        host(url).isNotEmpty() -> host(url)
        else -> "Link"
    }

    /**
     * Spotify links cannot be downloaded directly: spotdl needs a full Python
     * environment that does not exist on Android. Ask Spotify's public oEmbed
     * endpoint for the track's name, then search YouTube for it, which is the
     * same fallback yank's desktop build uses when spotdl is missing.
     */
    fun spotifySearchQuery(url: String): String? {
        val endpoint = "https://open.spotify.com/oembed?url=" + URLEncoder.encode(url, "UTF-8")
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000
                readTimeout = 12000
                setRequestProperty("Accept", "application/json")
            }
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val title = json.optString("title").trim()
            val artist = json.optString("author_name").trim()
            when {
                title.isEmpty() -> null
                artist.isEmpty() -> title
                title.contains(artist, ignoreCase = true) -> title
                else -> "$artist $title"
            }
        } catch (t: Throwable) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
