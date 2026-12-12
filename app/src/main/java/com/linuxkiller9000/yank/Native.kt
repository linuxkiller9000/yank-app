package com.linuxkiller9000.yank

import android.content.Context
import java.io.File

/**
 * Runs one download from a link to a finished file, natively: extract, fetch,
 * join. No process is started, nothing is unpacked, and every stage is reported
 * with real numbers.
 */
object Native {

    /** Set by the queue's cancel button; each transfer checks it as it reads. */
    @Volatile
    var cancelRequested: Boolean = false

    class Listener(
        val onTitle: (String) -> Unit,
        val onDetail: (String) -> Unit,
        val onProgress: (Int) -> Unit
    )

    class Result(
        val file: File,
        val video: Boolean,
        val sidecars: List<File> = emptyList(),
        /** A still picture: it goes to Pictures, and there is nothing to probe for video. */
        val image: Boolean = false
    )

    /** Set by the queue before a download starts; aria2 needs it to start its job. */
    @Volatile
    var appContext: Context? = null

    /** Which transfer attempted the last job, so a failed row can say so. */
    @Volatile
    var lastPath: String = ""

    /** The file a transfer actually produced. It is not always the name it was given:
     *  a stream that could not be rewritten is kept under the extension its bytes have. */
    @Volatile
    var lastWritten: File? = null

    /** What the transfer actually did: every URL, its answer, and the first bytes that came
     *  back. A failure he cannot send us is the same problem as a silent no-op. */
    @Volatile
    var lastTransfer: String = ""

    /** The path the router chose for the current link, kept for the row and the log. */
    @Volatile
    var lastRoute: String = ""

    fun options(url: String, audioOnly: Boolean): List<Option> {
        return Sources.options(Sources.info(resolveTarget(url).url), audioOnly)
    }

    /** Where a link actually resolves to, and what it matched if it was Spotify. */
    private class Target(val url: String, val match: Sources.TrackMatch?, val trackName: String = "")

    /**
     * Spotify is a catalogue, not a file host: read the track and artist from the
     * link, then find a copy of it on SoundCloud or YouTube.
     */
    private fun resolveTarget(url: String): Target {
        if (!Links.isSpotify(url)) return Target(url, null)
        val (artist, title) = Links.spotifyTrack(url)
            ?: throw NotAvailable("Spotify did not say what that track is. Try the link again.")
        val lookup = Sources.findTrack(artist, title)
        val match = lookup.match
            ?: throw NotAvailable("No good match for $artist - $title. ${lookup.trace}")
        return Target(match.url, match, "$artist - $title")
    }

    fun run(
        context: Context,
        prefs: Prefs,
        url: String,
        wantVideo: Boolean,
        selector: String?,
        subtitles: String?,
        tmp: File,
        listener: Listener
    ): Result {
        cancelRequested = false
        appContext = context.applicationContext
        // One place decides the path, and the row carries its reason from the start.
        val route = Router.route(url)
        lastRoute = route.reason
        if (route.path == Router.Path.UNSUPPORTED) throw NotAvailable(route.reason)
        listener.onDetail(route.reason)
        val target = resolveTarget(url)
        if (target.match != null) {
            listener.onTitle(target.trackName.ifBlank { target.match.title })
            listener.onDetail("Matched on ${target.match.site}: ${target.match.title} (found from the Spotify link)")
        }
        val info = Sources.info(target.url)
        // Name the engine that produced the media, on the row and in the log.
        val engine = Sources.lastEngine
        if (engine.isNotBlank()) listener.onDetail("Read by $engine")
        if (target.match == null) listener.onTitle(info.title)
        listener.onDetail("Choosing the best file…")

        val cap = prefs.videoQuality.toIntOrNull() ?: 0
        val plan = Sources.pick(info, selector, wantVideo, cap)
        val name = safeName(info.title)
        val headers = mediaHeaders(target.url)

        if (plan.image != null) {
            val raw = File(tmp, "$name.picture")
            transfer(plan.image, withStreamHeaders(headers, plan.image), raw, listener, "Downloading the picture", from = 0, to = 99)
            val ext = Media.imageType(raw) ?: run {
                raw.delete()
                throw NotAvailable("That picture came back as something this phone cannot open, so nothing was saved.")
            }
            val out = File(tmp, "$name.$ext")
            if (!raw.renameTo(out)) {
                raw.copyTo(out, overwrite = true)
                raw.delete()
            }
            if (out.length() <= 0L) throw NotAvailable("The picture download produced an empty file.")
            return Result(out, false, emptyList(), image = true)
        }

        if (plan.muxed != null) {
            val out = File(tmp, "$name.${plan.muxed.ext}")
            transfer(
                plan.muxed,
                withStreamHeaders(headers, plan.muxed),
                out,
                listener,
                if (wantVideo) "Downloading video" else "Downloading",
                from = 0,
                to = 99
            )
            return Result(out, wantVideo)
        }

        if (!wantVideo && plan.demux && plan.muxed != null) {
            // The only file is a video with the sound inside it. Fetch it, then take the
            // audio track out with the framework's own demuxer: no encoder, no size.
            val video = File(tmp, "$name.source.${plan.muxed.ext}")
            transfer(plan.muxed, withStreamHeaders(headers, plan.muxed), video, listener, "Downloading", from = 0, to = 88)
            listener.onDetail("Taking the sound out of the video…")
            listener.onProgress(92)
            val raw = File(tmp, "$name.sound")
            val ext = Media.stripAudio(video, raw)
            video.delete()
            if (ext == null) throw NotAvailable("That file had no audio track in it, so there was no sound to save.")
            val out = File(tmp, "$name.$ext")
            if (!raw.renameTo(out)) {
                raw.copyTo(out, overwrite = true)
                raw.delete()
            }
            listener.onProgress(99)
            return Result(out, false)
        }

        if (!wantVideo) {
            val audio = plan.audio ?: throw NotAvailable("This link has no audio stream Yank can fetch.")
            val out = File(tmp, "$name.${audio.ext}")
            lastWritten = null
            transfer(audio, withStreamHeaders(headers, audio), out, listener, "Downloading", from = 0, to = 99)
            return Result(lastWritten ?: out, false)
        }

        val video = plan.video ?: throw NotAvailable("This link has no video stream Yank can fetch.")
        val audio = plan.audio ?: throw NotAvailable("This link has no audio Yank can join to the video.")

        val videoFile = File(tmp, "$name.video.${video.ext}")
        val audioFile = File(tmp, "$name.audio.${audio.ext}")

        transfer(video, withStreamHeaders(headers, video), videoFile, listener, "Downloading video", from = 0, to = 72)
        transfer(audio, withStreamHeaders(headers, audio), audioFile, listener, "Downloading audio", from = 72, to = 94)

        listener.onDetail("Merging video and audio…")
        listener.onProgress(96)
        val out = File(tmp, "$name.mp4")
        Muxer.join(videoFile, audioFile, out)
        videoFile.delete()
        audioFile.delete()

        val sidecars = mutableListOf<File>()
        val subtitleMode = subtitles ?: "off"
        if (subtitleMode != "off") {
            // A subtitle that will not come cannot take the download with it, and it
            // cannot hang it either: the fetch gets its own thread and a time limit.
            // Whatever happens, the video is already written and is what he asked for.
            val fetched = runCatching {
                val box = arrayOfNulls<File>(1)
                val worker = Thread { box[0] = subtitleFile(info, subtitleMode, headers, tmp, name) }
                worker.isDaemon = true
                worker.start()
                worker.join(20_000)
                if (worker.isAlive) null else box[0]
            }.getOrNull()
            if (fetched != null) sidecars.add(fetched)
            else listener.onDetail("Subtitles did not come through. The video is saved.")
        }
        listener.onProgress(99)
        return Result(out, true, sidecars)
    }

    /**
     * The page's headers, with the ones the extractor said this file needs on top.
     * A stream read by yt-dlp carries its own; the native readers carry none and use
     * the page's.
     */
    internal fun withStreamHeaders(page: Map<String, String>, stream: MediaStream): Map<String, String> =
        if (stream.headers.isEmpty()) page else page + stream.headers

    /** The stream's own URL first, then every alternate it brought, no duplicates. */
    internal fun fileUrls(stream: MediaStream): List<String> =
        (listOf(stream.url) + stream.alternates).filter { it.isNotBlank() }.distinct()

    private fun transfer(
        stream: MediaStream,
        headers: Map<String, String>,
        dest: File,
        listener: Listener,
        label: String,
        from: Int,
        to: Int
    ) {
        val context = appContext ?: throw NotAvailable("The download backend is not ready yet.")
        var lastPercent = -1
        val ariaReady = Aria2.start(context)
        val record = StringBuilder()
        fun note(line: String) {
            record.append(line).append('\n')
            lastTransfer = record.toString()
        }
        var path = if (ariaReady) {
            "via aria2"
        } else {
            "via built-in (aria2 did not start: ${Aria2.lastError() ?: "no reason given"})"
        }
        lastPath = path
        // Say it on the row straight away: a reason only shown at 100% is a reason
        // nobody reads.
        if (!ariaReady) listener.onDetail("$label · $path")

        fun report(done: Long, total: Long, speed: Long) {
            if (total > 0) {
                val fraction = (done.toDouble() / total).coerceIn(0.0, 1.0)
                val percent = from + ((to - from) * fraction).toInt()
                if (percent != lastPercent) {
                    lastPercent = percent
                    listener.onProgress(percent)
                    val rate = if (speed > 0) " · ${Media.humanSize(speed)}/s" else ""
                    listener.onDetail("$label · $percent%$rate · $path")
                }
            } else if (done > 0) {
                listener.onDetail("$label · ${Media.humanSize(done)} · $path")
            }
        }

        if (stream.hls) {
            // An HLS playlist is fetched piece by piece and then rewritten into one
            // normal file, so the library gets something it can seek in.
            val pieces = File(dest.parentFile, dest.name + ".frag")
            try {
                Hls.download(
                    stream.url,
                    headers,
                    pieces,
                    onProgress = { done, total ->
                        if (total > 0) report(done, total, 0)
                    },
                    cancelled = { cancelRequested },
                    fetchPiece = { pieceUrl, pieceFile ->
                        val aria = runCatching {
                            Aria2.download(context, pieceUrl, headers, pieceFile, { }, { cancelRequested })
                        }
                        if (aria.isSuccess) {
                            aria.getOrThrow()
                        } else {
                            val failure = aria.exceptionOrNull()
                            if (failure is Net.Cancelled) throw failure
                            path = "via built-in (aria2: ${failure?.message?.take(50) ?: "stopped"})"
                            lastPath = path
                            Net.download(pieceUrl, headers, pieceFile, { _, _ -> }, { cancelRequested })
                        }
                    }
                )
                listener.onDetail("Finishing the audio file…")
                val rewritten = runCatching { Muxer.remux(pieces, dest) }
                if (rewritten.isSuccess) {
                    lastWritten = dest
                    return
                }
                // The join is not the download. If the pieces are already a container this
                // phone can open, keep them and say plainly what they are; throwing away a
                // finished download because a rewrite failed is worse than an odd extension.
                val ext = Media.audioExtOf(pieces)
                if (ext == null || ext == "ts") {
                    throw NotAvailable(
                        "That stream downloaded, but it could not be turned into a file this phone plays" +
                            (if (ext != null) " (it came as $ext)" else "") + "."
                    )
                }
                val kept = File(dest.parentFile, dest.nameWithoutExtension + "." + ext)
                pieces.copyTo(kept, overwrite = true)
                lastWritten = kept
                val spoken = when (ext) {
                    "webm" -> "Opus"
                    "ogg" -> "Ogg"
                    "mp3" -> "MP3"
                    "m4a" -> "AAC"
                    else -> ext.uppercase()
                }
                listener.onDetail("Saved as $spoken. This player may not play it.")
                return
            } finally {
                pieces.delete()
            }
            return
        }

        // One video can be published under several CDN hosts. A 403 from one of them
        // says nothing about the others, so every URL the reader found gets a turn
        // before the download is called failed.
        val urls = fileUrls(stream)
        var lastFailure: Throwable? = null
        for ((index, url) in urls.withIndex()) {
            if (cancelRequested) throw Net.Cancelled()
            if (index > 0) {
                dest.delete()
                listener.onDetail("$label · that file URL was refused, trying another (${index + 1} of ${urls.size})")
            }
            note("url: $url")
            if (path.startsWith("via aria2")) {
                val result = runCatching {
                    Aria2.download(context, url, headers, dest, { p -> report(p.done, p.total, p.speedBps) }, { cancelRequested })
                }
                if (result.isSuccess) {
                    lastWritten = dest
                    note("via aria2: ${dest.length()} bytes")
                    note(describe(dest))
                    return
                }
                note("aria2 failed: ${result.exceptionOrNull()?.message?.take(120) ?: "no reason"}")
                val failure = result.exceptionOrNull()
                if (failure is Net.Cancelled) throw failure
                // aria2 not delivering must never mean no file: finish it the built-in way.
                dest.delete()
                val why = (failure?.message ?: "unknown").take(60)
                path = "via built-in (aria2: $why)"
                lastPath = path
                listener.onDetail("$label · aria2 stopped, finishing with the built-in transfer")
            }
            try {
                Transfer.download(
                    url = url,
                    headers = headers,
                    dest = dest,
                    onProgress = { progress -> report(progress.done, progress.total, progress.speedBps) },
                    cancelled = { cancelRequested }
                )
                lastWritten = dest
                note("via built-in: ${dest.length()} bytes")
                note(describe(dest))
                return
            } catch (cancelled: Net.Cancelled) {
                throw cancelled
            } catch (t: Throwable) {
                lastFailure = t
                note("built-in failed: ${t.message?.take(120) ?: t.javaClass.simpleName}")
            }
        }
        val lastHost = runCatching { Links.host(urls.last()) }.getOrNull().orEmpty()
        throw NotAvailable(
            "Every file URL for this link was refused (${urls.size} tried" +
                (if (lastHost.isNotBlank()) ", last from $lastHost" else "") + "): " +
                (lastFailure?.message ?: "no reason given"),
            trail = record.toString().trim()
        )
    }

    /**
     * What arrived: the size, the first bytes escaped onto one line, and the content-type
     * the server would give for them. This is the line that turns "it did not work" into
     * something that can be fixed.
     */
    private fun describe(file: File): String {
        if (!file.isFile || file.length() <= 0) return "nothing was written"
        val head = runCatching {
            file.inputStream().use { stream ->
                val buffer = ByteArray(200)
                val read = stream.read(buffer)
                if (read <= 0) "" else String(buffer, 0, read, Charsets.ISO_8859_1)
            }
        }.getOrDefault("")
        val escaped = head.map { character ->
            when {
                character == '\n' -> "\\n"
                character == '\r' -> "\\r"
                character == '\t' -> "\\t"
                character.code in 0x20..0x7E -> character.toString()
                else -> "\\x%02x".format(character.code)
            }
        }.joinToString("")
        val kind = Media.sniffContainer(
            file.inputStream().use { stream ->
                val buffer = ByteArray(16)
                stream.read(buffer)
                buffer
            }
        ) ?: "unknown"
        return "first ${head.length} bytes ($kind): ${escaped.take(200)}"
    }

    private fun subtitleFile(
        info: MediaInfo,
        mode: String,
        headers: Map<String, String>,
        tmp: File,
        name: String
    ): File? {
        if (info.subtitles.isEmpty()) return null
        val chosen = if (mode == "english") {
            info.subtitles.firstOrNull { it.lang.startsWith("en", ignoreCase = true) }
        } else {
            info.subtitles.firstOrNull()
        } ?: return null
        val ext = chosen.ext.ifBlank { "vtt" }
        val lang = chosen.lang.ifBlank { "sub" }
        val file = File(tmp, "$name.$lang.$ext")
        Net.download(chosen.url, headers, file, { _, _ -> }) { cancelRequested }
        return if (file.length() > 0) file else null
    }

    private fun mediaHeaders(pageUrl: String): Map<String, String> {
        val host = Links.host(pageUrl)
        val map = mutableMapOf<String, String>()
        // The exact string the page was read with. googlevideo binds the file to it,
        // and a different UA on the transfer is a 403 with no body.
        map["User-Agent"] = if (host.contains("tiktok")) Net.MOBILE_UA else Net.DESKTOP_UA
        val referer = when {
            host.contains("tiktok") -> "https://www.tiktok.com/"
            host.contains("instagram") || host.contains("cdninstagram") -> "https://www.instagram.com/"
            host.contains("facebook") || host.contains("fbcdn") -> "https://www.facebook.com/"
            host.contains("twimg") || host.contains("twitter") || host.contains("x.com") -> "https://x.com/"
            host.contains("soundcloud") || host.contains("sndcdn") -> "https://soundcloud.com/"
            else -> null
        }
        referer?.let { map["Referer"] = it }
        // A CDN checks the session of the site it serves, not its own host, so the
        // cookie is asked for under the site's domain. Without this the TikTok CDN
        // answers 403 to a file URL the reader had just been given.
        val cookieUrl = referer ?: pageUrl
        val site = when {
            host.contains("tiktok") -> "tiktok"
            host.contains("instagram") || host.contains("cdninstagram") -> "instagram"
            host.contains("facebook") || host.contains("fbcdn") -> "facebook"
            else -> null
        }
        val stored = Sources.cookieFor?.invoke(cookieUrl).orEmpty()
        val fromPage = site?.let { PageCookies.forSite(it) }.orEmpty()
        val cookie = PageCookies.merge(stored, fromPage)
        if (cookie.isNotBlank()) map["Cookie"] = cookie
        return map
    }

    /**
     * A title turned into a filename a person can read in their gallery.
     *
     * Titles arrive HTML-escaped, sometimes twice over, and captions are full of
     * invisible formatting characters: right-to-left marks, zero-width joiners, emoji
     * variation selectors. Left in, they become a filename like "&amp;#x200e;...&amp;quot;".
     * So the entities are decoded, the invisible characters dropped, the illegal ones
     * replaced, and the whole thing capped.
     */
    internal fun safeName(title: String): String {
        val decoded = decodeEntities(title)
        val visible = decoded.filterNot { it.isInvisible() }
        val cleaned = visible
            .replace(Regex("""[\\/:*?"<>|\n\r\t]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trim('.')
        val trimmed = if (cleaned.length > 90) cleaned.take(90).trim().trim('.') else cleaned
        return trimmed.ifBlank { "Yank download" }
    }

    /** "&amp;#x200e;" twice over becomes the character it was meant to be. */
    internal fun decodeEntities(text: String): String {
        var current = text
        repeat(3) {
            val next = current
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace(Regex("""&#x([0-9a-fA-F]{1,6});""")) { match ->
                    runCatching { String(Character.toChars(match.groupValues[1].toInt(16))) }.getOrDefault("")
                }
                .replace(Regex("""&#(\d{1,7});""")) { match ->
                    runCatching { String(Character.toChars(match.groupValues[1].toInt())) }.getOrDefault("")
                }
            if (next == current) return current
            current = next
        }
        return current
    }

    /** Formatting characters that take space in a filename and show nothing. */
    private fun Char.isInvisible(): Boolean {
        val code = code
        return code in 0x200B..0x200F || code in 0x202A..0x202E || code in 0x2060..0x2069 ||
            code == 0xFE0E || code == 0xFE0F || code == 0x200D || code == 0xFEFF || code < 0x20
    }
}
