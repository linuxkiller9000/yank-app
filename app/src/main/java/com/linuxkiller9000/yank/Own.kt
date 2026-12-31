package com.linuxkiller9000.yank

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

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
        // A share link is a redirect, not a post: /share/... only says where to look, so it
        // is followed first and the post is read from where it lands.
        var link = url.trim()
        var parsed = instagramPost(link)
        if (parsed == null || parsed.second) {
            val landed = runCatching { Net.get(link, webHeaders(link), 20000) }.getOrNull()?.url
            if (landed != null && landed != link) {
                link = landed
                parsed = instagramPost(link) ?: parsed
            }
        }
        val post = parsed
            ?: throw NotAvailable(
                "That link could not be read as an Instagram post. Paste the post's own link, or just its shortcode.",
                routeRan = false
            )
        val code = post.first
        val mediaId = post.third ?: shortcodeToId(code)
        if (code.isEmpty() && mediaId == null) {
            throw NotAvailable("That Instagram link has no post in it.")
        }
        val trace = mutableListOf<String>()
        val streams = mutableListOf<MediaStream>()

        fun note(name: String, reply: Net.Reply?) {
            val verdict = when {
                reply == null -> "no answer"
                instagramHasPost(reply.body, code) -> "the post is in it"
                reply.body.length < 4000 -> "a short page, probably a wall"
                else -> "${reply.body.length} bytes, no post data"
            }
            trace.add(
                if (reply == null) "$name: no answer"
                else "$name: HTTP ${reply.code}, ${reply.body.length} bytes, $verdict"
            )
        }

        fun take(name: String, reply: Net.Reply?) {
            note(name, reply)
            if (reply == null || reply.code !in 200..299) return
            if (streams.isNotEmpty()) return
            val link = instagramMediaUrl(reply.body, code) ?: return
            streams.add(MediaStream(link, MediaStream.Kind.MUXED, 0, "avc", "mp4", 0, null))
        }

        // A public post is reachable with no session at all if the request looks like the
        // web app: the app id header and the browser's own fetch headers. The JSON paths
        // come first because a login interstitial is an HTML page, never JSON.
        // The embed goes first now. A signed-out request for the post's own page comes
        // back as the application shell: 470 KB, no post in it, no og:image, nothing.
        // The embed page is the one Instagram still builds around the post, and it
        // carries the post's own JSON inside a contextJSON string. The page is kept as
        // a fallback in case that flips back; the JSON endpoint and the media API stay
        // last, because one is gone and the other wants a session.
        var embed: Net.Reply? = null
        if (code.isNotBlank()) {
            embed = runCatching {
                Net.get("https://www.instagram.com/p/$code/embed/captioned/", webHeaders(link), 20000)
            }.getOrNull()
            take("embed", embed)
        }
        if (streams.isEmpty() && code.isNotBlank()) {
            take(
                "embed (plain)",
                runCatching {
                    Net.get("https://www.instagram.com/p/$code/embed/", webHeaders(link), 20000)
                }.getOrNull()
            )
        }
        val page = runCatching {
            Net.get(if (code.isNotBlank()) "https://www.instagram.com/p/$code/" else link, webHeaders(link), 25000)
        }.getOrNull()
        take("page", page)
        if (streams.isEmpty() && code.isNotBlank()) {
            take(
                "json __a=1",
                runCatching {
                    Net.get("https://www.instagram.com/p/$code/?__a=1&__d=dis", webHeaders(link), 20000)
                }.getOrNull()
            )
        }
        if (streams.isEmpty() && mediaId != null) {
            take(
                "api media info",
                runCatching {
                    Net.get("https://i.instagram.com/api/v1/media/$mediaId/info/", appHeaders(link), 20000)
                }.getOrNull()
            )
        }

        val html = page?.body.orEmpty()
        val title = meta(html, "og:title") ?: "Instagram post"

        // The link decides first: only a /p/ link can be a still. A reel, a reels link, a
        // tv link, a story or a bare shortcode is video or unknown, and a poster frame
        // saved as the post is a silent wrong file. Then the page must carry a picture and
        // no video markers at all, so this can never run as a fallback after a video
        // attempt failed.
        val stillLink = instagramStillLink(link)
        if (streams.isEmpty() && stillLink) {
            // The embed's own JSON says whether the post is a video, which the page no
            // longer can. A poster frame saved as the post is worse than a failure, so
            // the picture is only taken when the post itself says it is not a video.
            val picture = instagramEmbedStill(embed?.body.orEmpty()) ?: instagramStill(html)
            if (picture != null) {
                return MediaInfo(
                    title = title,
                    uploader = "",
                    durationSec = 0,
                    streams = listOf(MediaStream(picture, MediaStream.Kind.IMAGE, 0, "", extOf(picture), 0, null)),
                    subtitles = emptyList(),
                    site = "Instagram"
                )
            }
        }

        if (streams.isEmpty()) {
            // Every attempt has been checked for the post itself, not for words. Only now
            // is a sign-in worth mentioning, and only as an option.
            throw NotAvailable(
                if (stillLink) {
                    "That post's page carried no video URL and no picture that could be proven a still, so nothing was saved."
                } else {
                    "No video URL came back for that post. A private or age-gated post needs an optional sign-in under Preferences."
                },
                trail = trace.joinToString("\n")
            )
        }
        return MediaInfo(
            title = title,
            uploader = "",
            durationSec = 0,
            streams = streams,
            subtitles = emptyList(),
            site = "Instagram"
        )
    }

    /**
     * The picture, but only when the post really is a still.
     *
     * og:image is present on every post, including a reel where it is the poster frame,
     * so this refuses whenever the page carries any sign of a video. A still that cannot
     * be proven is not offered: a poster frame saved as if it were the video is worse
     * than an honest failure.
     */
    /**
     * Only a /p/ link can be a still.
     *
     * A reel's page looks exactly like a photo's to any page reader: it carries og:image
     * (the poster frame) and often no video markers at all, because the video is fetched
     * later by the app. So the link has to decide the kind. /reel/, /reels/ and /tv/ are
     * video, full stop; a story has no post page; and a bare shortcode says nothing about
     * the kind, so it is not guessed at.
     */
    internal fun instagramStillLink(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val path = withScheme.substringAfter("://").substringBefore('?').substringBefore('#')
        val parts = path.split('/').filter { it.isNotBlank() }
        val afterHost = if (parts.isNotEmpty() && parts.first().contains('.')) parts.drop(1) else parts
        if (afterHost.size != 2) return false
        return afterHost[0].lowercase() == "p" && isShortcode(afterHost[1])
    }

    internal fun instagramStill(html: String): String? {
        if (html.isBlank()) return null
        val videoMarkers = listOf("video_url", "video_versions", "\"is_video\":true", "playable_url", "video_dash_manifest")
        if (videoMarkers.any { html.contains(it) }) return null
        val picture = meta(html, "og:image") ?: return null
        if (!picture.startsWith("http")) return null
        return largestInstagramImage(html, picture)
    }

    /**
     * The biggest copy of a picture the page offers. og:image is often a scaled preview,
     * and the page sometimes carries the original beside it.
     */
    private fun largestInstagramImage(html: String, fallback: String): String {
        val candidates = mutableListOf(fallback)
        regexFirst(html, """"display_url":"(.*?)"""")?.let { candidates.add(unescape(it)) }
        regexFirst(html, """"src":"(https:[^"]+?\.(?:jpg|jpeg|png|webp)[^"]*)"""")?.let { candidates.add(unescape(it)) }
        return candidates.filter { it.startsWith("http") }
            .maxByOrNull { it.length } ?: fallback
    }

    private fun extOf(url: String): String {
        val path = url.substringBefore('?').lowercase()
        return when {
            path.endsWith(".png") -> "png"
            path.endsWith(".webp") -> "webp"
            path.endsWith(".heic") -> "heic"
            else -> "jpg"
        }
    }

    /** What the web app sends: the app id plus the fetch headers a browser adds itself. */
    private fun webHeaders(url: String): MutableMap<String, String> =
        headers(url, Net.MOBILE_UA).apply {
            put("X-IG-App-ID", "936619743392459")
            put("Sec-Fetch-Site", "none")
            put("Sec-Fetch-Mode", "navigate")
            put("Sec-Fetch-Dest", "document")
            put("Sec-Fetch-User", "?1")
            put("Upgrade-Insecure-Requests", "1")
            put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        }

    /** What the Android app sends, which is what the media API answers. */
    private fun appHeaders(url: String): MutableMap<String, String> {
        val map = mutableMapOf(
            "User-Agent" to "Instagram 219.0.0.12.117 Android (33/13; 420dpi; 1080x2400; samsung; SM-G991B; o1s; exynos2100; en_US; 339056359)",
            "X-IG-App-ID" to "936619743392459",
            "Accept" to "*/*",
            "Accept-Language" to "en-US,en;q=0.9"
        )
        cookies(url)?.let { map["Cookie"] = it }
        return map
    }

    /**
     * The post's media out of a page or an embed, found structurally rather than by
     * looking for words: the video url, the video versions list, or the shared data and
     * graphql blobs Instagram ships in every post document. A page that merely contains
     * the word "login" is still a post page; a page without any of these is not.
     */
    internal fun instagramMediaUrl(body: String, code: String): String? {
        if (body.isBlank()) return null
        // The embed's own JSON first: a real parse of the post beats a pattern over the
        // document, and it is the only route that works for a signed-out request today.
        instagramContextPost(body)?.let { post ->
            post.optString("video_url").takeIf { it.startsWith("http") }?.let { return it }
            val versions = post.optJSONArray("video_versions")
            if (versions != null) {
                // Highest last, so the biggest copy is taken when Instagram lists several.
                for (index in versions.length() - 1 downTo 0) {
                    val url = versions.optJSONObject(index)?.optString("url").orEmpty()
                    if (url.startsWith("http")) return url
                }
            }
        }
        val patterns = listOf(
            """"video_url":"(.*?)"""",
            """"video_versions":\[\{"type":\d+,"url":"(.*?)"""",
            """"src":"(https:[^"]+?\.mp4[^"]*)"""",
            """"contentUrl":"(https:[^"]+?\.mp4[^"]*)""""
        )
        for (pattern in patterns) {
            val found = regexFirst(body, pattern) ?: continue
            val link = unescape(found).replace("\\u0026", "&").replace("\\/", "/")
            if (link.startsWith("http")) return link
        }
        // The shared data and graphql blobs keep the same keys but escaped inside a JSON
        // string, so the same search runs over the unescaped body as well.
        val relaxed = body.replace("\\u0026", "&").replace("\\/", "/").replace("&amp;", "&")
        for (pattern in patterns) {
            val found = regexFirst(relaxed, pattern) ?: continue
            val link = unescape(found)
            if (link.startsWith("http")) return link
        }
        return null
    }

    /** True when a page carries the post itself, judged by what is in it, not by words. */
    internal fun instagramHasPost(body: String, code: String): Boolean {
        if (body.isBlank()) return false
        if (instagramContextPost(body) != null) return true
        if (instagramMediaUrl(body, code) != null) return true
        val hasPayload = body.contains("shortcode_media") || body.contains("_sharedData") ||
            body.contains("xdt_api__v1__media") || body.contains("\"graphql\"")
        return hasPayload && body.contains(code)
    }

    /**
     * The post's own JSON out of the embed page's contextJSON string.
     *
     * The embed does not put the post in the document as plain JSON. It puts it in one
     * string, so every quote inside is escaped: the key arrives as \"video_url\" and the
     * file as https:\\/\\/scontent... A search for "video_url" over the raw page finds
     * nothing, which is exactly how a page carrying the post was being read as one that
     * carried nothing. This unescapes the string first and then parses it, so the answer
     * comes from the post's structure rather than from the shape of its escaping.
     */
    internal fun instagramContextPost(body: String): JSONObject? {
        if (body.isBlank()) return null
        val marker = "\"contextJSON\":\""
        var from = 0
        while (true) {
            val at = body.indexOf(marker, from)
            if (at < 0) return null
            val start = at + marker.length
            val end = endOfEscapedString(body, start)
            if (end < 0) return null
            val inner = runCatching {
                JSONTokener("\"" + body.substring(start, end) + "\"").nextValue() as String
            }.getOrNull()
            val post = inner?.let {
                runCatching {
                    JSONObject(it).optJSONObject("gql_data")?.optJSONObject("shortcode_media")
                }.getOrNull()
            }
            if (post != null) return post
            from = end
        }
    }

    /** Where a JSON string ends, counting a backslash as escaping the next character. */
    private fun endOfEscapedString(body: String, start: Int): Int {
        var index = start
        while (index < body.length) {
            when (body[index]) {
                '\\' -> index += 2
                '"' -> return index
                else -> index++
            }
        }
        return -1
    }

    /**
     * A still post's picture, from the embed's own JSON, and only when that JSON says the
     * post is not a video and none of its children is one. A carousel whose cover is a
     * poster frame is a video post wearing a photo's clothes.
     */
    internal fun instagramEmbedStill(body: String): String? {
        val post = instagramContextPost(body) ?: return null
        if (post.optBoolean("is_video", false)) return null
        val type = post.optString("__typename")
        if (type.endsWith("GraphVideo")) return null
        val children = post.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        if (children != null) {
            for (i in 0 until children.length()) {
                val node = children.optJSONObject(i)?.optJSONObject("node") ?: continue
                if (node.optBoolean("is_video", false)) return null
                if (node.optString("__typename").endsWith("GraphVideo")) return null
            }
        }
        val picture = post.optString("display_url")
        return if (picture.startsWith("http")) picture else null
    }

    /** The first media URL in a JSON body, whichever shape Instagram used. */
    private fun jsonMediaUrl(body: String): String? {
        val patterns = listOf(
            """"video_url":"(.*?)"""",
            """"playable_url":"(.*?)"""",
            """"url":"(https:[^"]+?\.mp4[^"]*)""""
        )
        for (pattern in patterns) {
            val found = regexFirst(body, pattern) ?: continue
            val link = unescape(found)
            if (link.startsWith("http")) return link
        }
        return null
    }

    /**
     * A post out of any shape a share produces: /p/, /reel/, /reels/, /tv/, /share/,
     * /stories/<user>/<id>, with or without a scheme, subdomain, query string, fragment
     * or trailing slash, and a bare shortcode on its own.
     *
     * Returns (shortcode, needsFollowing, mediaId): a share link has no code of its own,
     * a story has a numeric media id and no shortcode.
     */
    internal fun instagramPost(raw: String): Triple<String, Boolean, String?>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val path = withScheme.substringAfter("://").substringBefore('?').substringBefore('#')
        val parts = path.split('/').filter { it.isNotBlank() }
        val afterHost = if (parts.isNotEmpty() && parts.first().contains('.')) parts.drop(1) else parts
        if (afterHost.isEmpty()) return null
        val kinds = setOf("p", "reel", "reels", "tv", "share", "stories")

        val first = afterHost.first().lowercase()
        if (first == "stories") {
            // stories/<user>/<numeric id>
            val id = afterHost.getOrNull(2)?.takeIf { it.all { c -> c.isDigit() } }
            return Triple("", false, id)
        }
        if (first in kinds) {
            var index = 1
            // /share/reel/<code> names the kind twice.
            if (first == "share" && afterHost.getOrNull(1)?.lowercase() in kinds) index = 2
            val candidate = afterHost.getOrNull(index)
            if (candidate == null) return Triple("", true, null)
            if (isShortcode(candidate)) {
                return Triple(candidate, first == "share", null)
            }
            // /share/<opaque token> is a redirect with nothing usable in the path.
            return Triple("", true, null)
        }
        // A bare shortcode on its own, with no URL around it. A single path segment that
        // looks like a shortcode is usually a profile name, so it is not guessed at.
        if (afterHost.size == 1 && !trimmed.contains('/') && !trimmed.contains('.') && isShortcode(afterHost[0])) {
            return Triple(afterHost[0], false, null)
        }
        return null
    }

    private fun isShortcode(text: String): Boolean =
        text.length in 5..24 && text.all { it.isLetterOrDigit() || it == '_' || it == '-' }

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
    /** The first line of a response body, short enough for a row. */
    private fun firstLine(body: String): String =
        body.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }?.take(80).orEmpty()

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
