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
    fun serviceLabel(url: String): String {
        val known = SiteProfiles.forUrl(url)?.name
        if (known != null) return known
        return host(url).ifEmpty { "Link" }
    }

    /**
     * A Spotify link is a catalogue entry, not a file. Its embed page carries the
     * track and the artists in its own JSON, and its oEmbed endpoint carries the
     * title, both without any sign-in. That pair is what we search elsewhere for a
     * copy we can actually download.
     */
    fun spotifyTrack(url: String): Pair<String, String>? {
        val id = Regex("""spotify\.com/(?:intl-[a-z-]+/)?track/([A-Za-z0-9]+)""").find(url)
            ?.groupValues?.get(1)
        val clean = url.substringBefore('?').substringBefore('&')

        if (id != null) {
            val embed = runCatching {
                Net.get("https://open.spotify.com/embed/track/$id", emptyMap(), 15000)
            }.getOrNull()
            if (embed != null && embed.code in 200..299) {
                val artist = Regex(""""artists":\s*\[\s*\{[^}]*?"name":"([^"]+)"""")
                    .find(embed.body)?.groupValues?.get(1)
                val title = Regex(""""name":"([^"]+)"""")
                    .find(embed.body)?.groupValues?.get(1)
                if (!title.isNullOrBlank()) {
                    return (artist ?: "").trim() to title.trim()
                }
            }
        }

        val endpoint = "https://open.spotify.com/oembed?url=" + URLEncoder.encode(clean, "UTF-8")
        val reply = runCatching { Net.get(endpoint, mapOf("Accept" to "application/json"), 15000) }.getOrNull()
            ?: return null
        if (reply.code !in 200..299) return null
        val json = runCatching { JSONObject(reply.body) }.getOrNull() ?: return null
        val title = json.optString("title").trim()
        val artist = json.optString("author_name").trim()
        if (title.isBlank()) return null
        return artist to title
    }

    /** Kept for the older call sites: the pair as one search string. */
    fun spotifySearchQuery(url: String): String? {
        val (artist, title) = spotifyTrack(url) ?: return null
        return when {
            artist.isBlank() -> title
            title.contains(artist, ignoreCase = true) -> title
            else -> "$artist $title"
        }
    }
}
