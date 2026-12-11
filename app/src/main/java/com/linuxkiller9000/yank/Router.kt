package com.linuxkiller9000.yank

/**
 * One place that decides how a link is handled, and says why in a line short
 * enough to sit on the row.
 *
 * The decision is made from the link alone, before anything is fetched, so the
 * row can say what Yank is about to do and a failure can say which path it was
 * on. Nothing here replaces a working path: it only chooses between them.
 */
object Router {

    enum class Path {
        /** A catalogue link: read the track, then find it where it can be fetched. */
        SPOTIFY_LOOKUP,

        /** One of Yank's own readers, for a site NewPipe Extractor does not cover. */
        OWN_READER,

        /** YouTube through the built-in extractor: separate video and audio, joined here. */
        YOUTUBE,

        /** SoundCloud through the built-in extractor: HLS pieces, joined here. */
        SOUNDCLOUD,

        /** Any other site the built-in extractor knows. */
        NEWPIPE,

        /** A site no native reader covers, handled by the yt-dlp that ships in the app. */
        YTDLP,

        /** Nothing here can read it, and the row says so instead of guessing. */
        UNSUPPORTED
    }

    /**
     * A chosen path, the site's name, the line the row carries, and the transfer
     * the path ends in: "aria2" for plain ranged HTTP, "built-in" for HLS pieces
     * that have to be fetched in order, "none" when nothing will be fetched.
     */
    data class Route(
        val path: Path,
        val site: String,
        val reason: String,
        val transfer: String
    )

    fun route(url: String): Route {
        val host = Links.host(url)
        if (host.isEmpty()) {
            return Route(Path.UNSUPPORTED, "Link", "That is not a link Yank can open.", "none")
        }
        if (Links.isSpotify(url)) {
            return Route(
                Path.SPOTIFY_LOOKUP,
                "Spotify",
                "Spotify is a catalogue, not a file: reading the track, then looking for it on SoundCloud, YouTube, then YouTube Music",
                "aria2"
            )
        }
        val own = Own.siteName(url)
        if (own != null) {
            return Route(
                Path.OWN_READER,
                own,
                "$own: read by Yank's own reader, then the file link it found is fetched directly",
                "aria2"
            )
        }
        return when (val service = Sources.serviceNameFor(url)) {
            "YouTube" -> Route(
                Path.YOUTUBE,
                "YouTube",
                "YouTube: video and audio fetched separately, then joined on the phone",
                "aria2"
            )
            "SoundCloud" -> Route(
                Path.SOUNDCLOUD,
                "SoundCloud",
                "SoundCloud: streamed in pieces and joined into one file, because its stream has no byte ranges to share",
                "built-in"
            )
            null -> if (YtDlp.isAvailable()) {
                Route(
                    Path.YTDLP,
                    host,
                    "$host: not a site Yank's own readers know, so yt-dlp reads it",
                    "aria2"
                )
            } else {
                Route(
                    Path.UNSUPPORTED,
                    host,
                    "No reader for $host, and yt-dlp did not start. ${YtDlp.describe()}",
                    "none"
                )
            }
            else -> Route(Path.NEWPIPE, service, "$service: read by the built-in extractor", "aria2")
        }
    }
}
