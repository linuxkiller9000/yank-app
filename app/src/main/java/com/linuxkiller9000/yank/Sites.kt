package com.linuxkiller9000.yank

/**
 * What this build actually reads, and what a site needs before it hands over a file.
 *
 * Every line describes the code that ships today: YouTube and SoundCloud through the
 * built-in extractor, TikTok, X, Instagram and Facebook through Yank's own readers,
 * and Spotify links matched to the same track on YouTube Music. This list used to be
 * written from what a bundled yt-dlp could do, which stopped being true when the
 * extractors became native; a site list that promises more than the app can do is
 * worse than a short one.
 */
object Sites {

    enum class State { WORKS, NEEDS_LOGIN, UNVERIFIED }

    data class Entry(
        val name: String,
        val hosts: List<String>,
        val state: State,
        val note: String
    )

    val entries = listOf(
        Entry(
            "YouTube",
            listOf("youtube.com", "youtu.be", "m.youtube.com"),
            State.WORKS,
            "Works with the built-in extractor. If YouTube asks for a bot check, that is the network rather than the app; signing in under Preferences settles it."
        ),
        Entry(
            "SoundCloud",
            listOf("soundcloud.com", "on.soundcloud.com"),
            State.WORKS,
            "Checked against a real track: the audio came down with no login."
        ),
        Entry(
            "Spotify",
            listOf("open.spotify.com", "spotify.com", "spotify.link"),
            State.WORKS,
            "A Spotify link is matched to the same track on YouTube Music and saved from there. No Spotify account is used, and a wrong match is possible on unusual releases."
        ),
        Entry(
            "TikTok",
            listOf("tiktok.com", "vm.tiktok.com"),
            State.UNVERIFIED,
            "Yank's own reader. A public post needs no login. Not confirmed on a phone yet: the file server refused the transfer on the last report, and the fix for that is in this build."
        ),
        Entry(
            "Instagram",
            listOf("instagram.com"),
            State.NEEDS_LOGIN,
            "Yank's own reader. Public posts are read without a login; a private post needs a sign-in under Preferences."
        ),
        Entry(
            "Facebook",
            listOf("facebook.com", "fb.watch", "m.facebook.com"),
            State.NEEDS_LOGIN,
            "Yank's own reader. Public videos are read through Facebook's public player; friends-only posts need a sign-in under Preferences."
        ),
        Entry(
            "X (Twitter)",
            listOf("x.com", "twitter.com"),
            State.UNVERIFIED,
            "Yank's own reader, through X's public post data. Not confirmed on a phone yet."
        ),
        Entry(
            "Anything else",
            emptyList(),
            State.UNVERIFIED,
            "Not read yet. Yank names the reason instead of failing silently, and nothing is sent to a service that is not listed here."
        )
    )

    fun forUrl(url: String): Entry? {
        val host = Links.host(url)
        if (host.isEmpty()) return null
        return entries.firstOrNull { entry ->
            entry.hosts.any { host == it || host.endsWith(".$it") }
        }
    }

    /** Turn a yt-dlp error into something a person can act on. */
    fun explain(raw: String): String {
        val text = raw.lowercase()
        return when {
            text.contains("ip address is blocked") ->
                "The site blocked this network for that post."
            text.contains("sign in to confirm") || text.contains("not a bot") ->
                "YouTube asked for a sign-in check. Try again, or sign in under Preferences."
            text.contains("login required") || text.contains("log in") || text.contains("sign in") ||
                text.contains("cookies") || text.contains("authentication") || text.contains("rate-limit") ->
                "This site needs you signed in. Preferences, Sign in to a site, then try the link again."
            text.contains("go+") || text.contains("premium") || text.contains("subscription") ->
                "That track needs a paid subscription on the site."
            text.contains("geo") || text.contains("region") || text.contains("country") ->
                "The site does not offer that item in your region."
            text.contains("404") || text.contains("not found") ->
                "The site says that item does not exist."
            text.contains("unsupported url") || text.contains("no suitable extractor") ->
                "Yank does not support that site yet."
            text.contains("video unavailable") || text.contains("not available") ||
                text.contains("private") || text.contains("does not exist") ->
                "That link is not available any more."
            text.contains("no video formats found") ->
                "That page has no downloadable media."
            else -> raw.take(140)
        }
    }

    /** What a failure lets the person do next, instead of only reading prose. */
    enum class Fix { NONE, SIGN_IN, UPDATE_ENGINE, RETRY }

    fun fixFor(raw: String): Fix {
        val text = raw.lowercase()
        return when {
            text.contains("sign in to confirm") || text.contains("not a bot") ||
                text.contains("login required") || text.contains("log in") ||
                text.contains("use --cookies") || text.contains("authentication") ||
                text.contains("age-restricted") || text.contains("rate-limit") ||
                text.contains("private") || text.contains("members only") -> Fix.SIGN_IN
            text.contains("nsig extraction failed") || text.contains("only images are available") ||
                text.contains("signature extraction") || text.contains("unable to extract") ||
                text.contains("some formats may be missing") -> Fix.UPDATE_ENGINE
            text.contains("http error 429") || text.contains("too many requests") -> Fix.RETRY
            text.contains("connection") || text.contains("timed out") || text.contains("network") -> Fix.RETRY
            else -> Fix.NONE
        }
    }
}
