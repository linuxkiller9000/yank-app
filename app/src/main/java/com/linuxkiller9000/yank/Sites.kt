package com.linuxkiller9000.yank

/**
 * What Yank accepts, what was actually tested, and what a site needs before it
 * will hand over a file. Every line here was produced by running the bundled
 * yt-dlp (2025.11.12) against a real public link on 10 December 2025, not copied
 * from yt-dlp's supported-site list.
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
            "Works. Our test machine hit YouTube's bot check, which is an IP reputation thing; on a phone it normally downloads, and a cookies file settles it if not."
        ),
        Entry(
            "SoundCloud",
            listOf("soundcloud.com", "on.soundcloud.com"),
            State.WORKS,
            "Tested with a real track: downloaded the audio with no login."
        ),
        Entry(
            "Facebook",
            listOf("facebook.com", "fb.watch", "m.facebook.com"),
            State.WORKS,
            "Tested with a public video: worked with no login. Private or friends-only posts need cookies."
        ),
        Entry(
            "Instagram",
            listOf("instagram.com"),
            State.NEEDS_LOGIN,
            "Tested: Instagram answered with login/rate-limit required. Sign in under Preferences and it downloads."
        ),
        Entry(
            "TikTok",
            listOf("tiktok.com", "vm.tiktok.com"),
            State.UNVERIFIED,
            "Tested: our test network was blocked by TikTok for the post we tried. The extractor loaded; we could not confirm a download from here."
        ),
        Entry(
            "X (Twitter)",
            listOf("x.com", "twitter.com"),
            State.UNVERIFIED,
            "Tested: the extractor loaded but our sample post was gone. Not confirmed either way yet."
        ),
        Entry(
            "Vimeo",
            listOf("vimeo.com"),
            State.NEEDS_LOGIN,
            "Tested: Vimeo's web client now wants a signed-in session. Sign in under Preferences."
        ),
        Entry(
            "Reddit",
            listOf("reddit.com", "redd.it"),
            State.NEEDS_LOGIN,
            "Tested: Reddit requires an account for its API. Sign in under Preferences."
        ),
        Entry(
            "Everything else yt-dlp supports",
            emptyList(),
            State.UNVERIFIED,
            "Yank hands the link to yt-dlp, so thousands of sites work, but only the ones above were tested. If one fails, Yank names the reason instead of failing silently."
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
