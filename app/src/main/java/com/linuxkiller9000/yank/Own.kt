package com.linuxkiller9000.yank

import org.json.JSONArray
import org.json.JSONObject

/**
 * The sites NewPipe Extractor does not cover. Each one is a small reader of the
 * public page the site already serves to a browser: no python, no yt-dlp, no
 * external binary. When a site changes its page, only that one reader breaks, and
 * it says so instead of pretending.
 */
object Own {

    private val tiktokHosts = listOf("tiktok.com", "vm.tiktok.com", "vt.tiktok.com")
    private val xHosts = listOf("x.com", "twitter.com", "t.co")
    private val instagramHosts = listOf("instagram.com", "instagr.am")
    private val facebookHosts = listOf("facebook.com", "fb.watch", "m.facebook.com", "fb.com")

    /** Which of our own readers handles this link, or null when none does. */
    fun siteName(url: String): String? {
        val host = Links.host(url)
        if (host.isEmpty()) return null
        return when {
            matches(host, tiktokHosts) -> "TikTok"
            matches(host, xHosts) -> "X"
            matches(host, instagramHosts) -> "Instagram"
            matches(host, facebookHosts) -> "Facebook"
            else -> null
        }
    }

    fun handles(url: String): Boolean {
        val host = Links.host(url)
        if (host.isEmpty()) return false
        val all = tiktokHosts + xHosts + instagramHosts + facebookHosts
        return all.any { host == it || host.endsWith(".$it") }
    }

    fun info(url: String): MediaInfo {
        val host = Links.host(url)
        return when {
            matches(host, tiktokHosts) -> tiktok(url)
            matches(host, xHosts) -> x(url)
            matches(host, instagramHosts) -> instagram(url)
            matches(host, facebookHosts) -> facebook(url)
            else -> throw NotAvailable("This link is not from a site Yank can read yet.")
        }
    }

    private fun matches(host: String, hosts: List<String>) = hosts.any { host == it || host.endsWith(".$it") }

    private fun cookies(url: String): String? =
        Sources.cookieFor?.invoke(url)?.takeIf { it.isNotBlank() }

    private fun headers(url: String, userAgent: String = Net.MOBILE_UA): MutableMap<String, String> {
        val map = mutableMapOf(
            "User-Agent" to userAgent,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9"
        )
        // The site's own cookies first, then whatever it handed us on this session's page.
        val site = siteName(url)?.lowercase()
        val merged = PageCookies.merge(cookies(url).orEmpty(), site?.let { PageCookies.forSite(it) }.orEmpty())
        if (merged.isNotBlank()) map["Cookie"] = merged
        return map
    }

    // ---- TikTok ---------------------------------------------------------------

    private fun tiktok(url: String): MediaInfo {
        val reply = Net.get(url, headers(url), 25000)
        val sent = if (cookies(url) != null) "with cookies" else "no cookies"
        if (reply.code !in 200..299) {
            throw NotAvailable("TikTok answered HTTP ${reply.code} $sent: ${describePage(reply.body)}")
        }
        val html = reply.body
        PageCookies.remember("tiktok", reply)

        val scope = runCatching {
            val json = scriptJson(html, "__UNIVERSAL_DATA_FOR_REHYDRATION__")
            JSONObject(json).getJSONObject("__DEFAULT_SCOPE__")
        }.getOrNull()

        val detail = scope?.optJSONObject("webapp.video-detail")
        val item = detail?.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
        if (detail != null && detail.has("statusCode") && item == null) {
            val message = detail.optString("statusMsg").ifBlank { "TikTok would not serve this post" }
            throw NotAvailable("$message ($sent, page was ${describePage(html)})")
        }

        val video = item?.optJSONObject("video")
        val title = item?.optString("desc").orEmpty().ifBlank { meta(html, "og:title") ?: "TikTok video" }
        val duration = (video?.optInt("duration") ?: 0).toLong()

        val candidates = mutableListOf<MediaStream>()
        video?.optString("playAddr")?.takeIf { it.startsWith("http") }?.let {
            candidates.add(MediaStream(unescape(it), MediaStream.Kind.MUXED, 0, "avc", "mp4", 0, null))
        }
        video?.optString("downloadAddr")?.takeIf { it.startsWith("http") }?.let {
            candidates.add(MediaStream(unescape(it), MediaStream.Kind.MUXED, 0, "avc", "mp4", 0, null))
        }
        video?.optJSONArray("bitrateInfo")?.let { info ->
            for (i in 0 until info.length()) {
                val entry = info.optJSONObject(i) ?: continue
                val play = entry.optJSONObject("PlayAddr") ?: continue
                val list = play.optJSONArray("UrlList") ?: continue
                val first = if (list.length() > 0) list.optString(0) else continue
                if (!first.startsWith("http")) continue
                candidates.add(
                    MediaStream(
                        unescape(first),
                        MediaStream.Kind.MUXED,
                        0,
                        "avc",
                        "mp4",
                        entry.optInt("Bitrate") / 1000,
                        null
                    )
                )
            }
        }
        if (candidates.isEmpty()) {
            regexFirst(html, """"playAddr":"(.*?)"""")?.let {
                candidates.add(MediaStream(unescape(it), MediaStream.Kind.MUXED, 0, "avc", "mp4", 0, null))
            }
        }
        if (candidates.isEmpty()) {
            throw NotAvailable("TikTok did not put a video file in this page ($sent, page was ${describePage(html)}). It may need a fresh link.")
        }

        val usable = candidates.filter { it.url.isNotBlank() }
        val best = usable.maxByOrNull { it.bitrateKbps }
            ?: throw NotAvailable("TikTok did not put a video file in this page.")
        // TikTok publishes the same file under several hosts, and the one the page
        // names first is regularly the one that refuses an unsigned request. The rest
        // travel with the stream so the transfer can try them.
        val others = usable.filter { it.url != best.url }.map { it.url }.distinct()
        return MediaInfo(
            title = title,
            uploader = item?.optJSONObject("author")?.optString("uniqueId").orEmpty(),
            durationSec = duration,
            streams = listOf(best.copy(alternates = others)),
            subtitles = emptyList(),
            site = "TikTok"
        )
    }

    // ---- X --------------------------------------------------------------------

    private fun x(url: String): MediaInfo {
        val id = Regex("""/status(?:es)?/(\d+)""").find(url)?.groupValues?.get(1)
            ?: throw NotAvailable("That X link does not point at a single post.")

        val syndication = runCatching {
            Net.get(
                "https://cdn.syndication.twimg.com/tweet-result?id=$id&lang=en&token=a",
                mapOf("User-Agent" to Net.DESKTOP_UA, "Accept" to "application/json"),
                20000
            )
        }.getOrNull()

        val streams = mutableListOf<MediaStream>()
        var title = "X post"

        if (syndication != null && syndication.code in 200..299) {
            val json = runCatching { JSONObject(syndication.body) }.getOrNull()
            title = json?.optString("text").orEmpty().lineSequence().firstOrNull()?.take(120) ?: title
            val media = json?.optJSONArray("mediaDetails")
            collectXVariants(media, streams)
        }

        if (streams.isEmpty()) {
            val page = runCatching { Net.get(url, headers(url, Net.DESKTOP_UA), 25000) }.getOrNull()
            val html = page?.body.orEmpty()
            Regex("""https://video\.twimg\.com/[^"'\\\s]+?\.mp4""").findAll(html).forEach { match ->
                streams.add(MediaStream(unescape(match.value), MediaStream.Kind.MUXED, 0, "avc", "mp4", 0, null))
            }
            if (title == "X post") {
                title = meta(html, "og:title") ?: title
            }
        }

        if (streams.isEmpty()) {
            throw NotAvailable("That X post has no video, or X would not show it without signing in.")
        }
        return MediaInfo(
            title = title.ifBlank { "X post" },
            uploader = "",
            durationSec = 0,
            streams = streams.distinctBy { it.url },
            subtitles = emptyList(),
            site = "X"
        )
    }

    private fun collectXVariants(media: JSONArray?, into: MutableList<MediaStream>) {
        if (media == null) return
        for (i in 0 until media.length()) {
            val entry = media.optJSONObject(i) ?: continue
            val info = entry.optJSONObject("video_info") ?: continue
            val variants = info.optJSONArray("variants") ?: continue
            for (j in 0 until variants.length()) {
                val variant = variants.optJSONObject(j) ?: continue
                val type = variant.optString("content_type")
                val link = variant.optString("url")
                if (!type.contains("mp4") || !link.startsWith("http")) continue
                into.add(
                    MediaStream(
                        link,
                        MediaStream.Kind.MUXED,
                        0,
                        "avc",
                        "mp4",
                        variant.optInt("bitrate") / 1000,
                        null
                    )
                )
            }
        }
    }

    // ---- Instagram -------------------------------------------------------------

    private fun instagram(url: String): MediaInfo {
        val code = Regex("""/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            ?: throw NotAvailable("That Instagram link does not point at a single post.")

        val cookie = cookies(url)
        // The embed page serves a public post's media with no sign-in, so it is tried
        // before the full page. A private post still needs cookies.
        val embed = runCatching {
            Net.get(
                "https://www.instagram.com/p/$code/embed/captioned/",
                headers(url, Net.DESKTOP_UA),
                20000
            )
        }.getOrNull()?.body.orEmpty()
        val pageHeaders = headers("https://www.instagram.com/p/$code/", Net.DESKTOP_UA)
        val pageJar = pageHeaders["Cookie"]
        val pageSent = if (pageJar.isNullOrBlank()) "no cookies" else "cookies sent (${pageJar.split(";").count { it.contains("=") }})"
        val page = runCatching {
            Net.get(
                "https://www.instagram.com/p/$code/",
                pageHeaders + mapOf(
                    "X-IG-App-ID" to "936619743392459",
                    "Sec-Fetch-Mode" to "navigate"
                ),
                25000
            )
        }.getOrNull()

        val html = page?.body.orEmpty()
        page?.let { PageCookies.remember("instagram", it) }
        val title = meta(html, "og:title") ?: meta(embed, "og:title") ?: "Instagram post"

        val streams = mutableListOf<MediaStream>()
        val extraVersions = mutableListOf<String>()
        val video = regexFirst(html, """"video_url":"(.*?)"""")
            ?: meta(html, "og:video")
            ?: regexFirst(embed, """"video_url":"(.*?)"""")
            ?: meta(embed, "og:video")
        if (video != null && video.startsWith("http")) {
            streams.add(MediaStream(unescape(video), MediaStream.Kind.MUXED, 0, "avc", "mp4", 0, null))
        }
        var apiTrace = "no app API call"
        if (streams.isEmpty()) {
            val mediaId = shortcodeToId(code)
            if (mediaId != null) {
                val api = runCatching {
                    Net.get(
                        "https://i.instagram.com/api/v1/media/$mediaId/info/",
                        mapOf(
                            "User-Agent" to "Instagram 219.0.0.12.117 Android (33/13; 420dpi; 1080x2400; samsung; SM-G991B; o1s; exynos2100; en_US; 339056359)",
                            "X-IG-App-ID" to "936619743392459",
                            "Accept" to "*/*"
                        ) + (cookie?.let { mapOf("Cookie" to it) } ?: emptyMap()),
                        20000
                    )
                }.getOrNull()
                apiTrace = if (api == null) {
                    "app API: no answer"
                } else {
                    "app API: HTTP ${api.code}, ${describePage(api.body)}"
                }
                if (api != null && api.code in 200..299) {
                    val items = runCatching {
                        JSONObject(api.body).getJSONArray("items").optJSONObject(0)
                    }.getOrNull()
                    val versions = items?.optJSONArray("video_versions")
                    if (versions != null) {
                        for (i in 1 until versions.length()) {
                            versions.optJSONObject(i)?.optString("url")?.takeIf { it.startsWith("http") }
                                ?.let { extra -> extraVersions.add(unescape(extra)) }
                        }
                    }
                    if (versions != null && versions.length() > 0) {
                        val first = versions.optJSONObject(0)
                        val link = first?.optString("url").orEmpty()
                        if (link.startsWith("http")) {
                            streams.add(
                                MediaStream(
                                    link,
                                    MediaStream.Kind.MUXED,
                                    0,
                                    "avc",
                                    "mp4",
                                    first?.optInt("bitrate")?.div(1000) ?: 0,
                                    null
                                )
                            )
                        }
                    }
                }
            }
        }

        if (streams.isEmpty()) {
            val embedJar = headers("https://www.instagram.com/p/$code/embed/captioned/", Net.DESKTOP_UA)["Cookie"]
            val embedSent = if (embedJar.isNullOrBlank()) "no cookies" else "cookies sent (${embedJar.split(";").count { it.contains("=") }})"
            val state = "embed $embedSent: " + describePage(embed) +
                "; page $pageSent: " + (if (page == null) "no answer" else "HTTP ${page.code}, ${describePage(html)}") +
                "; $apiTrace"
            if (cookie == null) {
                throw NotAvailable("Instagram wants you signed in for this post. $state")
            }
            throw NotAvailable("Instagram did not hand over a video for this post. $state")
        }

        // The same post is usually served under several CDN URLs across the embed, the
        // page and the app API. Hand them all to the transfer as fallbacks.
        val alsoSeen = listOfNotNull(
            regexFirst(html, """"video_url":"(.*?)""""),
            meta(html, "og:video"),
            regexFirst(embed, """"video_url":"(.*?)""""),
            meta(embed, "og:video")
        ).map { unescape(it) }.filter { it.startsWith("http") } + extraVersions
        val chosen = streams.first()
        val extras = (alsoSeen + streams.drop(1).map { it.url })
            .filter { it != chosen.url }.distinct()
        return MediaInfo(
            title = title,
            uploader = "",
            durationSec = 0,
            streams = listOf(chosen.copy(alternates = (chosen.alternates + extras).distinct())),
            subtitles = emptyList(),
            site = "Instagram"
        )
    }

    private fun shortcodeToId(code: String): String? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var value = 0L
        for (character in code) {
            val index = alphabet.indexOf(character)
            if (index < 0) return null
            value = value * 64 + index
        }
        return if (value > 0) value.toString() else null
    }

    // ---- Facebook --------------------------------------------------------------

    private fun facebook(url: String): MediaInfo {
        // The public player embed serves a post's video with no sign-in at all, which
        // is how a public post should work. The page itself comes second.
        val embed = "https://www.facebook.com/plugins/video.php?href=" +
            java.net.URLEncoder.encode(url, "UTF-8") + "&show_text=false"
        val attempts = listOf(
            embed,
            url,
            url.replace("://www.facebook.com", "://mbasic.facebook.com")
                .replace("://facebook.com", "://mbasic.facebook.com")
        ).distinct()

        var html = ""
        val trace = mutableListOf<String>()
        for (attempt in attempts) {
            // The cookies are looked up for the page actually being fetched, not for the
            // link he pasted. A fb.watch short link carries no cookies of its own, while
            // the facebook.com page it points at carries all of them.
            val attemptHeaders = headers(attempt, Net.DESKTOP_UA)
            val jar = attemptHeaders["Cookie"]
            val sent = if (jar.isNullOrBlank()) "no cookies" else "cookies sent (${jar.split(";").count { it.contains("=") }})"
            val reply = runCatching { Net.get(attempt, attemptHeaders, 25000) }.getOrNull()
            if (reply == null) {
                trace.add("${Links.host(attempt)} $sent: no answer")
                continue
            }
            trace.add("${Links.host(attempt)} $sent: HTTP ${reply.code}, ${describePage(reply.body)}")
            if (reply.code !in 200..299) continue
            html = reply.body
            PageCookies.remember("facebook", reply)
            if (html.contains("playable_url") || html.contains("hd_src")) break
        }

        val patterns = listOf(
            """"playable_url_quality_hd":"(.*?)"""",
            """"playable_url":"(.*?)"""",
            """hd_src:"(.*?)"""",
            """sd_src:"(.*?)""""
        )
        val streams = mutableListOf<MediaStream>()
        for (pattern in patterns) {
            val found = regexFirst(html, pattern) ?: continue
            val link = unescape(found)
            if (!link.startsWith("http")) continue
            if (streams.any { it.url == link }) continue
            streams.add(MediaStream(link, MediaStream.Kind.MUXED, 0, "avc", "mp4", 0, null))
        }

        if (streams.isEmpty()) {
            throw NotAvailable(
                "Facebook did not put a video file in this page. Tried: " + trace.joinToString("; ") +
                    ". A private or friends-only post needs a sign-in under Preferences."
            )
        }
        return MediaInfo(
            title = meta(html, "og:title") ?: "Facebook video",
            uploader = "",
            durationSec = 0,
            streams = withAlternates(streams),
            subtitles = emptyList(),
            site = "Facebook"
        )
    }

    /**
     * When a page lists the same file under more than one URL, every stream carries the
     * others as its alternates. A CDN refusing one URL is not the link being dead, and
     * the transfer tries the rest before it reports a failure.
     */
    private fun withAlternates(streams: List<MediaStream>): List<MediaStream> {
        if (streams.size < 2) return streams
        val all = streams.map { it.url }.distinct()
        return streams.map { stream ->
            val others = all.filter { it != stream.url }
            if (stream.alternates.isEmpty()) stream.copy(alternates = others) else stream
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private fun scriptJson(html: String, id: String): String {
        val marker = "id=\"$id\""
        val start = html.indexOf(marker)
        if (start < 0) throw NotAvailable("That page did not include the data Yank reads.")
        val open = html.indexOf('>', start)
        val close = html.indexOf("</script>", open)
        if (open < 0 || close < 0) throw NotAvailable("That page did not include the data Yank reads.")
        return html.substring(open + 1, close).trim()
    }

    private fun meta(html: String, property: String): String? {
        val pattern = Regex(
            """<meta[^>]+(?:property|name)=["']${Regex.escape(property)}["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        val match = pattern.find(html) ?: return null
        return unescape(match.groupValues[1])
    }

    private fun regexFirst(html: String, pattern: String): String? =
        runCatching { Regex(pattern).find(html)?.groupValues?.get(1) }.getOrNull()

    /**
     * What a page we just fetched actually is, in a few words, for a failure row. A
     * login wall and a JavaScript shell fail the same way but need different fixes, and
     * the difference is invisible from the outside.
     */
    private fun describePage(body: String): String {
        val lower = body.lowercase()
        return when {
            body.isEmpty() -> "an empty page"
            lower.contains("playable_url") || lower.contains("hd_src") -> "the video data is there"
            lower.contains("checkpoint") || lower.contains("you must log in") ||
                lower.contains("log in to continue") || lower.contains("loginform") -> "a login wall"
            body.length < 4000 && (lower.contains("<script") || lower.contains("javascript")) ->
                "a script shell, ${body.length} bytes"
            lower.contains("cookies") && lower.contains("consent") -> "a consent page"
            else -> "${body.length} bytes, no video data in it"
        }
    }

    /**
     * A media URL out of a page is written for JSON or for HTML, not for a request.
     * A leftover &amp; or \u0026 sends the fetch to a different path, and the CDN
     * answers 403 to a URL it never signed.
     */
    private fun unescape(text: String): String = text
        .replace("\\u0026", "&")
        .replace("\\u003d", "=")
        .replace("\\/", "/")
        .replace("&amp;", "&")
        .replace("\\u002F", "/")
        .replace("\\u002f", "/")
        .replace("\\u0026", "&")
        .replace("\\u003D", "=")
        .replace("\\u003d", "=")
        .replace("\\u0025", "%")
        .replace("\\/", "/")
        .replace("&amp;", "&")
}
