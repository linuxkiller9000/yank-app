package com.linuxkiller9000.yank

/**
 * Per-site rules. Ported (GPL-3.0 to GPL-3.0) from media_downloader's
 * per-site modules, https://github.com/MSC72m/media_downloader, which is where
 * these particular quirks were worked out. Only the rules that earn their place
 * are here: a site that needs its own format string, its own browser headers, or
 * that has only one sensible answer so the format sheet would just be a delay.
 */
object SiteProfiles {

    /** A desktop Chrome string: several sites hand a phone a worse file, or nothing. */
    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    data class Profile(
        val name: String,
        val hosts: List<String>,
        /** Sent as --user-agent when the site behaves better as a desktop browser. */
        val userAgent: String? = null,
        /** Sent as --referer. */
        val referer: String? = null,
        /** Replaces the audio selector, e.g. SoundCloud only ever has audio. */
        val audioSelector: String? = null,
        /** Replaces the video selector entirely. */
        val videoSelector: String? = null,
        /** One sensible answer: skip the format sheet and queue at once. */
        val singleChoice: Boolean = false,
        /** What the user has to do before this site will hand anything over. */
        val loginHint: String? = null
    )

    val profiles = listOf(
        Profile(
            name = "YouTube",
            hosts = listOf("youtube.com", "youtu.be", "m.youtube.com", "music.youtube.com")
        ),
        Profile(
            name = "TikTok",
            hosts = listOf("tiktok.com", "vm.tiktok.com", "vt.tiktok.com"),
            userAgent = DESKTOP_UA,
            videoSelector = "best",
            singleChoice = true
        ),
        Profile(
            name = "Instagram",
            hosts = listOf("instagram.com", "instagr.am"),
            userAgent = DESKTOP_UA,
            singleChoice = true,
            loginHint = "Instagram wants you signed in for most posts."
        ),
        Profile(
            name = "Facebook",
            hosts = listOf("facebook.com", "fb.watch", "m.facebook.com", "fb.com"),
            userAgent = DESKTOP_UA,
            singleChoice = true
        ),
        Profile(
            name = "X",
            hosts = listOf("x.com", "twitter.com", "t.co"),
            userAgent = DESKTOP_UA
        ),
        Profile(
            name = "SoundCloud",
            hosts = listOf("soundcloud.com", "on.soundcloud.com", "m.soundcloud.com"),
            userAgent = DESKTOP_UA,
            audioSelector = "bestaudio/best",
            singleChoice = true
        ),
        Profile(
            name = "Pinterest",
            hosts = listOf("pinterest.com", "pin.it", "pinterest.co.uk"),
            userAgent = DESKTOP_UA,
            singleChoice = true
        ),
        Profile(
            name = "Vimeo",
            hosts = listOf("vimeo.com"),
            userAgent = DESKTOP_UA
        ),
        Profile(
            name = "Reddit",
            hosts = listOf("reddit.com", "redd.it", "v.redd.it"),
            userAgent = DESKTOP_UA
        ),
        Profile(
            name = "Spotify",
            hosts = listOf("spotify.com", "open.spotify.com"),
            singleChoice = true
        )
    )

    fun forUrl(url: String): Profile? {
        val host = Links.host(url)
        if (host.isEmpty()) return null
        return profiles.firstOrNull { profile ->
            profile.hosts.any { host == it || host.endsWith(".$it") }
        }
    }

    fun nameFor(url: String): String = forUrl(url)?.name ?: Links.host(url).ifEmpty { "Link" }

    /** SoundCloud and Spotify only ever produce audio, whatever mode is selected. */
    fun isAudioOnly(url: String): Boolean {
        val name = forUrl(url)?.name ?: return false
        return name == "SoundCloud" || name == "Spotify"
    }
}
