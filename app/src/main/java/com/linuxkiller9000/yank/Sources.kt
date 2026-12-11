package com.linuxkiller9000.yank

import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod

/** One downloadable stream as an extractor reported it. */
data class MediaStream(
    val url: String,
    val kind: Kind,
    val height: Int,
    val codec: String,
    val ext: String,
    val bitrateKbps: Int,
    val sizeBytes: Long?,
    /** True when the URL is an HLS playlist that has to be fetched piece by piece. */
    val hls: Boolean = false
) {
    enum class Kind { MUXED, VIDEO, AUDIO }

    val isAvc: Boolean get() = codec.startsWith("avc") || codec.startsWith("h264")
    val isAac: Boolean get() = ext == "m4a"
}

data class Subtitle(val url: String, val lang: String, val name: String, val ext: String)

data class MediaInfo(
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val streams: List<MediaStream>,
    val subtitles: List<Subtitle>,
    val site: String
) {
    fun videoOnly(): List<MediaStream> = streams.filter { it.kind == MediaStream.Kind.VIDEO }
    fun audio(): List<MediaStream> = streams.filter { it.kind == MediaStream.Kind.AUDIO }
    fun muxed(): List<MediaStream> = streams.filter { it.kind == MediaStream.Kind.MUXED }
}

/** A row in the "what can I get from this link" sheet, free of any Android type. */
data class Option(
    val label: String,
    val detail: String,
    val selector: String,
    val video: Boolean,
    val sizeBytes: Long?
)

/** What a selector resolved to: one file, or a video plus the audio to join to it. */
data class Plan(val video: MediaStream?, val audio: MediaStream?, val muxed: MediaStream?, val ext: String)

class NotAvailable(message: String) : Exception(message)

/**
 * Turns a link into streams, and a chosen format back into the streams to fetch.
 * YouTube and SoundCloud come from NewPipe Extractor; the rest are our own small
 * extractors in Own.kt. Nothing here starts a process or unpacks anything.
 */
object Sources {

    /** Supplied by the app: the WebView cookies for a URL, if the user signed in. */
    @Volatile
    var cookieFor: ((String) -> String?)? = null

    @Volatile
    private var started = false

    private val lock = Any()

    fun init() {
        if (started) return
        synchronized(lock) {
            if (started) return
            NewPipe.init(NpDownloader())
            started = true
        }
    }

    fun handles(url: String): Boolean = Own.handles(url) || newPipeService(url) != null

    private fun newPipeService(url: String): Any? = try {
        init()
        NewPipe.getServiceByUrl(url)
    } catch (t: Throwable) {
        null
    }

    /** The name of the built-in extractor that reads this link, or null if none does. */
    fun serviceNameFor(url: String): String? = runCatching {
        init()
        NewPipe.getServiceByUrl(url).serviceInfo?.name
    }.getOrNull()

    fun info(url: String): MediaInfo {
        if (Own.handles(url)) return Own.info(url)
        return newPipeInfo(url)
    }

    private fun newPipeInfo(url: String): MediaInfo {
        init()
        val service = try {
            NewPipe.getServiceByUrl(url)
        } catch (t: Throwable) {
            throw NotAvailable("This link is not from a site Yank can read yet.")
        }
        val extractor = try {
            service.getStreamExtractor(url)
        } catch (t: Throwable) {
            throw NotAvailable("This link is not a single video or track.")
        }
        try {
            extractor.fetchPage()
        } catch (t: Throwable) {
            throw NotAvailable(friendly(t))
        }

        val duration = runCatching { extractor.length }.getOrDefault(0L)
        val title = runCatching { extractor.name }.getOrDefault("").orEmpty()
        val uploader = runCatching { extractor.uploaderName }.getOrDefault("").orEmpty()

        val streams = mutableListOf<MediaStream>()

        runCatching { extractor.videoOnlyStreams }.getOrNull()?.forEach { stream ->
            val progressive = stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
            if (!progressive && stream.deliveryMethod != DeliveryMethod.HLS) return@forEach
            if (!stream.isUrl) return@forEach
            val height = if (stream.height > 0) stream.height else heightFromResolution(stream.resolution)
            if (height <= 0) return@forEach
            val format = stream.format
            streams.add(
                MediaStream(
                    url = stream.url ?: return@forEach,
                    kind = MediaStream.Kind.VIDEO,
                    height = height,
                    codec = (stream.codec ?: "").lowercase().ifBlank { codecFromFormat(format) },
                    ext = suffixOf(format, "mp4"),
                    bitrateKbps = normaliseBitrate(stream.bitrate),
                    sizeBytes = null,
                    hls = !progressive
                )
            )
        }

        runCatching { extractor.audioStreams }.getOrNull()?.forEach { stream ->
            val progressive = stream.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
            if (!progressive && stream.deliveryMethod != DeliveryMethod.HLS) return@forEach
            if (!stream.isUrl) return@forEach
            val format = stream.format
            val kbps = normaliseBitrate(
                if (stream.averageBitrate > 0) stream.averageBitrate else stream.bitrate
            )
            streams.add(
                MediaStream(
                    url = stream.url ?: return@forEach,
                    kind = MediaStream.Kind.AUDIO,
                    height = 0,
                    codec = (stream.codec ?: "").lowercase().ifBlank { codecFromFormat(format) },
                    ext = suffixOf(format, "m4a"),
                    bitrateKbps = kbps,
                    sizeBytes = null,
                    hls = !progressive
                )
            )
        }

        runCatching { extractor.videoStreams }.getOrNull()?.forEach { stream ->
            if (stream.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP) return@forEach
            if (!stream.isUrl) return@forEach
            val height = if (stream.height > 0) stream.height else heightFromResolution(stream.resolution)
            val format = stream.format
            streams.add(
                MediaStream(
                    url = stream.url ?: return@forEach,
                    kind = MediaStream.Kind.MUXED,
                    height = height,
                    codec = (stream.codec ?: "").lowercase().ifBlank { codecFromFormat(format) },
                    ext = suffixOf(format, "mp4"),
                    bitrateKbps = normaliseBitrate(stream.bitrate),
                    sizeBytes = null
                )
            )
        }

        if (streams.isEmpty()) {
            throw NotAvailable("This link has no downloadable stream that Yank can fetch.")
        }

        val subtitles = mutableListOf<Subtitle>()
        runCatching { extractor.subtitlesDefault }.getOrNull()?.forEach { sub ->
            runCatching {
                if (!sub.isUrl) return@forEach
                val link = sub.url ?: return@forEach
                val ext = sub.extension.orEmpty().ifBlank { sub.format?.suffix.orEmpty() }.ifBlank { "vtt" }
                subtitles.add(
                    Subtitle(
                        url = link,
                        lang = sub.languageTag ?: sub.locale?.language ?: "",
                        name = sub.displayLanguageName ?: sub.name ?: "",
                        ext = ext
                    )
                )
            }
        }

        return MediaInfo(
            title = title.ifBlank { "Yank download" },
            uploader = uploader,
            durationSec = duration,
            streams = withSizes(streams, duration),
            subtitles = subtitles,
            site = service.serviceInfo?.name ?: "Link"
        )
    }

    /**
     * The bitrates a resolution can plausibly carry, in kbps. An estimate outside
     * its own resolution's band is not a size, it is a misread number, and a wrong
     * size makes the whole list look broken.
     */
    internal fun bitrateBand(height: Int): IntRange = when {
        height <= 0 -> 24..512          // audio only
        height <= 144 -> 30..600
        height <= 240 -> 60..900
        height <= 360 -> 100..1500
        height <= 480 -> 200..2500
        height <= 720 -> 400..5000
        height <= 1080 -> 700..10000
        height <= 1440 -> 1500..25000
        else -> 2000..60000
    }

    /** Sizes the extractor did not give: bitrate times length, when both look sane. */
    internal fun withSizes(streams: List<MediaStream>, durationSec: Long): List<MediaStream> {
        if (durationSec <= 0) return streams
        val estimated = streams.map { stream ->
            if (stream.sizeBytes != null || stream.bitrateKbps <= 0) return@map stream
            if (stream.bitrateKbps !in bitrateBand(stream.height)) return@map stream
            val bytes = stream.bitrateKbps * 1000L / 8L * durationSec
            // A guard against an extractor reporting bits-per-second where kbps was
            // expected: an hour of video that claims to be 3 GB is not plausible.
            if (bytes in 10_000L..(8L * 1024 * 1024 * 1024)) {
                stream.copy(sizeBytes = bytes)
            } else {
                stream
            }
        }
        return dropOutOfLineSizes(estimated)
    }

    /**
     * A smaller resolution cannot be bigger than a larger one. Where the numbers
     * disagree, the number that cannot be right is dropped rather than shown: the
     * row then says the size is unknown, which is honest.
     */
    internal fun dropOutOfLineSizes(streams: List<MediaStream>): List<MediaStream> {
        val video = streams.filter { it.kind != MediaStream.Kind.AUDIO && it.sizeBytes != null }
            .sortedByDescending { it.height }
        val rejected = mutableSetOf<String>()
        for (i in 1 until video.size) {
            val lower = video[i]
            val higher = video[i - 1]
            val lowBytes = lower.sizeBytes ?: continue
            val highBytes = higher.sizeBytes ?: continue
            // A lower resolution can never be bigger than a higher one.
            if (lowBytes >= highBytes) rejected.add(lower.url)
        }
        if (rejected.isEmpty()) return streams
        return streams.map { if (it.url in rejected) it.copy(sizeBytes = null) else it }
    }

    private fun normaliseBitrate(raw: Int): Int = when {
        raw <= 0 -> 0
        // YouTube's itag bitrates are kbps; SoundCloud reports bps.
        raw > 100_000 -> raw / 1000
        else -> raw
    }

    private fun suffixOf(format: MediaFormat?, fallback: String): String {
        val suffix = format?.suffix?.lowercase().orEmpty()
        return when (suffix) {
            "mp4" -> "mp4"
            "m4a" -> "m4a"
            "webm" -> "webm"
            "mp3" -> "mp3"
            "opus" -> "opus"
            "ogg" -> "ogg"
            "flac" -> "flac"
            "3gp" -> "3gp"
            "" -> fallback
            else -> suffix
        }
    }

    private fun codecFromFormat(format: MediaFormat?): String = when (format) {
        MediaFormat.MPEG_4 -> "avc"
        MediaFormat.M4A -> "aac"
        MediaFormat.WEBM -> "vp9"
        MediaFormat.WEBMA, MediaFormat.WEBMA_OPUS, MediaFormat.OPUS -> "opus"
        MediaFormat.MP3, MediaFormat.MP2 -> "mp3"
        MediaFormat.FLAC -> "flac"
        else -> ""
    }

    private fun heightFromResolution(resolution: String?): Int {
        val text = resolution ?: return 0
        return Regex("""(\d{3,4})p""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    private fun friendly(t: Throwable): String {
        val message = (t.message ?: t.javaClass.simpleName).lowercase()
        return when {
            message.contains("429") || message.contains("too many requests") ->
                "The site is rate limiting right now. Wait a minute and tap retry."
            message.contains("not a bot") ->
                "YouTube asked this network to prove it is not a bot. That is usually the network, not the app: try again on mobile data, or sign in under Preferences."
            message.contains("sign in") || message.contains("login") || message.contains("private") ->
                "This one needs you signed in. Add the site under Preferences first."
            message.contains("age") -> "This video is age restricted and needs a signed-in account."
            message.contains("unavailable") || message.contains("404") ->
                "The site says that video is gone or private."
            else -> t.message ?: "The site would not hand over this link."
        }
    }

    // ---- choices and selection ------------------------------------------------

    fun options(info: MediaInfo, audioOnly: Boolean): List<Option> {
        val out = mutableListOf<Option>()
        val muxable = info.audio().firstOrNull { it.isAac }
            ?: info.audio().firstOrNull { it.ext == "mp3" }

        if (!audioOnly) {
            val heights = info.videoOnly()
                .filter { it.isAvc || info.videoOnly().none { v -> v.isAvc } }
                .map { it.height }
                .distinct()
                .sortedDescending()
            heights.forEach { height ->
                val stream = info.videoOnly()
                    .filter { it.height == height }
                    .maxByOrNull { if (it.isAvc) 1 else 0 }
                    ?: return@forEach
                val audio = muxable
                // Without the video's own size there is no total: audio alone would
                // read as the size of the video and be wrong by a factor of ten.
                val size = stream.sizeBytes?.let { videoBytes -> videoBytes + (audio?.sizeBytes ?: 0L) }
                out.add(
                    Option(
                        label = "${height}p",
                        detail = buildString {
                            append(if (stream.isAvc) "mp4 · H.264" else "mp4 · ${stream.codec.ifBlank { "other" }}")
                            if (audio == null) append(" · audio may not join") else if (!audio.isAac) append(" · audio mp3")
                            if (size != null) append(" · about ").append(Media.humanSize(size))
                            else append(" · size unknown")
                        },
                        selector = "v:$height",
                        video = true,
                        sizeBytes = size
                    )
                )
            }
            if (out.isEmpty()) {
                val single = info.muxed().maxByOrNull { it.height } ?: info.muxed().firstOrNull()
                if (single != null) {
                    out.add(
                        Option(
                            label = if (single.height > 0) "${single.height}p" else "Video",
                            detail = buildString {
                                append("mp4 · video and audio in one file")
                                single.sizeBytes?.let { append(" · about ").append(Media.humanSize(it)) }
                            },
                            selector = "x",
                            video = true,
                            sizeBytes = single.sizeBytes
                        )
                    )
                }
            }
        }

        val audio = bestAudioFor(info)
        if (audio != null) {
            out.add(
                Option(
                    label = if (audioOnly) "Audio" else "Audio only",
                    detail = buildString {
                        append(audio.ext)
                        if (audio.bitrateKbps > 0) append(" · ${audio.bitrateKbps} kbps")
                        audio.sizeBytes?.let { append(" · about ").append(Media.humanSize(it)) }
                    },
                    selector = "a:${audio.ext}",
                    video = false,
                    sizeBytes = audio.sizeBytes
                )
            )
        }

        if (out.isEmpty()) throw NotAvailable("This link has nothing Yank can fetch.")
        return out
    }

    private fun bestAudioFor(info: MediaInfo): MediaStream? {
        val all = info.audio()
        if (all.isEmpty()) return info.muxed().maxByOrNull { it.height }
        // m4a first: it is the one that can be joined to a video without a re-encode.
        val aac = all.filter { it.isAac }.maxByOrNull { it.bitrateKbps }
        if (aac != null) return aac
        val mp3 = all.filter { it.ext == "mp3" }.maxByOrNull { it.bitrateKbps }
        if (mp3 != null) return mp3
        return all.maxByOrNull { it.bitrateKbps }
    }

    fun pick(info: MediaInfo, selector: String?, wantVideo: Boolean, capHeight: Int): Plan {
        val wanted = selector?.trim().orEmpty()
        if (!wantVideo) {
            val chosen = when {
                wanted.startsWith("a:") -> {
                    val ext = wanted.removePrefix("a:")
                    info.audio().filter { it.ext == ext }.maxByOrNull { it.bitrateKbps }
                        ?: bestAudioFor(info)
                }
                else -> bestAudioFor(info)
            } ?: throw NotAvailable("This link has no audio stream.")
            if (chosen.kind == MediaStream.Kind.MUXED) {
                return Plan(video = null, audio = null, muxed = chosen, ext = chosen.ext)
            }
            if (chosen.ext == "webm" || chosen.codec == "opus") {
                throw NotAvailable(
                    "This one only offers Opus audio, which needs an encoder Yank does not ship. Try the video format instead."
                )
            }
            return Plan(video = null, audio = chosen, muxed = null, ext = chosen.ext)
        }

        if (wanted == "x") {
            val single = info.muxed().maxByOrNull { it.height }
                ?: throw NotAvailable("This link has no single-file video.")
            return Plan(video = null, audio = null, muxed = single, ext = single.ext)
        }

        val requested = wanted.removePrefix("v:").toIntOrNull()
        val videos = info.videoOnly().filter { it.isAvc }.ifEmpty { info.videoOnly() }
        val video = when {
            requested != null -> videos.filter { it.height == requested }.maxByOrNull { it.bitrateKbps }
                ?: videos.filter { it.height <= requested }.maxByOrNull { it.height }
            capHeight > 0 -> videos.filter { it.height <= capHeight }.maxByOrNull { it.height }
            else -> null
        } ?: videos.maxByOrNull { it.height }

        if (video == null) {
            val single = info.muxed().maxByOrNull { it.height }
                ?: throw NotAvailable("This link has no video stream Yank can read.")
            return Plan(video = null, audio = null, muxed = single, ext = single.ext)
        }

        val audio = info.audio().filter { it.isAac }.maxByOrNull { it.bitrateKbps }
            ?: info.audio().filter { it.ext == "mp3" }.maxByOrNull { it.bitrateKbps }
        if (audio == null) {
            val single = info.muxed().maxByOrNull { it.height }
            if (single != null) return Plan(video = null, audio = null, muxed = single, ext = single.ext)
            throw NotAvailable("This link has no audio track Yank can join to the video.")
        }
        return Plan(video = video, audio = audio, muxed = null, ext = "mp4")
    }

    // ---- YouTube search, used for Spotify links --------------------------------

    fun searchYouTube(query: String, limit: Int = 6): List<Pair<String, String>> {
        init()
        val service = NewPipe.getService(0) // YouTube
        val extractor = service.getSearchExtractor(query)
        extractor.fetchPage()
        val items = extractor.initialPage?.items ?: return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        for (item in items) {
            val stream = item as? org.schabi.newpipe.extractor.stream.StreamInfoItem ?: continue
            val url = stream.url ?: continue
            out.add(url to (stream.name ?: ""))
            if (out.size >= limit) break
        }
        return out
    }

    /** url, title, uploader */
    private fun searchService(serviceName: String, query: String, limit: Int = 8): List<Triple<String, String, String>> {
        init()
        val service = NewPipe.getService(serviceName)
        val extractor = service.getSearchExtractor(query)
        extractor.fetchPage()
        val items = extractor.initialPage?.items ?: return emptyList()
        val out = mutableListOf<Triple<String, String, String>>()
        for (item in items) {
            val stream = item as? org.schabi.newpipe.extractor.stream.StreamInfoItem ?: continue
            val url = stream.url ?: continue
            out.add(Triple(url, stream.name ?: "", stream.uploaderName ?: ""))
            if (out.size >= limit) break
        }
        return out
    }

    /**
     * YouTube Music search. It is not a separate NewPipe service: the YouTube
     * service switches to its music extractor when the first search filter is a
     * music one. Results are turned back into plain youtube.com watch links, so a
     * track matched there downloads through the same path as any other YouTube link.
     */
    private fun searchYouTubeMusic(query: String, limit: Int = 8): List<Triple<String, String, String>> {
        init()
        val service = NewPipe.getService(0)
        val handler = service.searchQHFactory.fromQuery(
            query,
            listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
            ""
        )
        val extractor = service.getSearchExtractor(handler)
        extractor.fetchPage()
        val items = extractor.initialPage?.items ?: return emptyList()
        val out = mutableListOf<Triple<String, String, String>>()
        for (item in items) {
            val stream = item as? org.schabi.newpipe.extractor.stream.StreamInfoItem ?: continue
            val url = watchUrl(stream.url) ?: continue
            out.add(Triple(url, stream.name ?: "", stream.uploaderName ?: ""))
            if (out.size >= limit) break
        }
        return out
    }

    /** Turns a music.youtube.com (or any YouTube) link into a plain watch link. */
    internal fun watchUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val id = Regex("[?&]v=([A-Za-z0-9_-]{6,})").find(url)?.groupValues?.get(1) ?: return null
        return "https://www.youtube.com/watch?v=$id"
    }

    /** The services a track is looked for on, in the order they are tried. */
    internal val trackSources = listOf("SoundCloud", "YouTube", "YouTube Music")

    private fun searchSource(source: String, query: String, limit: Int = 8): List<Triple<String, String, String>> =
        when (source) {
            "YouTube Music" -> searchYouTubeMusic(query, limit)
            else -> searchService(source, query, limit)
        }

    internal fun serviceNames(): List<String> = runCatching {
        init()
        NewPipe.getServices().map { it.serviceInfo?.name ?: "" }
    }.getOrDefault(emptyList())

    /** One track found on a site we can download from. */
    data class TrackMatch(val url: String, val title: String, val site: String, val score: Double)

    /**
     * A Spotify track exists somewhere we can fetch it. SoundCloud is tried first
     * because it is a music site and usually carries the real release, then
     * YouTube, then YouTube Music. Each source's candidates are scored the same
     * way, and a source is only skipped once nothing in it clears the threshold.
     */
    fun findTrack(artist: String, title: String): TrackMatch? {
        val query = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" ")
        var best: TrackMatch? = null
        val trace = StringBuilder()
        for (source in trackSources) {
            val results = try {
                searchSource(source, query)
            } catch (t: Throwable) {
                // A search that fails is not the same as a search that found nothing,
                // and the row has to say which one happened.
                trace.append(source).append(": ").append(t.message?.take(50) ?: "search failed").append("; ")
                continue
            }
            val scored = results.map { (url, name, uploader) ->
                TrackMatch(url, name, source, trackScore(artist, title, "$name $uploader"))
            }
            val top = scored.maxByOrNull { it.score }
            trace.append(source).append(": ").append(results.size).append(" found")
            if (top != null) {
                trace.append(", best ").append("%.2f".format(top.score))
                trace.append(" '").append(top.title.take(34)).append("'")
            }
            trace.append("; ")
            if (top != null) {
                if (best == null || top.score > best.score) best = top
                if (top.score >= thresholdFor(source)) {
                    lastTrackTrace = trace.toString().trimEnd(';', ' ')
                    return top
                }
            }
        }
        lastTrackTrace = trace.toString().trimEnd(';', ' ')
        // A weaker hit still beats nothing, as long as it names the artist.
        return best?.takeIf { it.score >= 0.4 }
    }

    /** What each source returned on the last lookup, for the row and the log. */
    @Volatile
    var lastTrackTrace: String = ""

    private fun thresholdFor(source: String): Double = when (source) {
        "SoundCloud" -> 0.55
        "YouTube Music" -> 0.5
        else -> 0.5
    }

    internal fun trackScore(artist: String, title: String, candidate: String): Double {
        val text = candidate.lowercase()
        val titleWords = words(title)
        val artistWords = words(artist)
        if (titleWords.isEmpty()) return 0.0
        var score = titleWords.count { it in text }.toDouble() / titleWords.size
        if (artistWords.isNotEmpty()) {
            val artistHits = artistWords.count { it in text }.toDouble() / artistWords.size
            score += artistHits * 0.4
        }
        if (text.contains("topic") || text.contains("vevo") || text.contains("official")) score += 0.15
        if (artist.isNotBlank() && text.contains(artist.lowercase())) score += 0.1
        // The track asked for, by that artist, is a match. It must never be thrown
        // away because a cover happened to score a little higher on word overlap.
        if (artistWords.isNotEmpty() &&
            titleWords.all { it in text } &&
            artistWords.all { it in text } &&
            badVersionPenalty(title, candidate) == 0.0
        ) {
            score = maxOf(score, 0.7)
        }
        score -= badVersionPenalty(title, candidate)
        return score.coerceIn(0.0, 1.5)
    }

    private fun badVersionPenalty(title: String, candidate: String): Double {
        val bad = listOf("cover", "remix", "slowed", "reverb", "8d", "sped up", "nightcore", "instrumental", "karaoke", "live")
        val asked = bad.filter { title.contains(it, ignoreCase = true) }
        return bad.count { candidate.contains(it, ignoreCase = true) && it !in asked } * 0.25
    }

    /** Picks the search result whose title looks most like the track asked for. */
    fun bestMatch(query: String): String? {
        val candidates = runCatching { searchYouTube(query) }.getOrNull() ?: return null
        var best: String? = null
        var bestScore = 0.0
        for ((url, title) in candidates) {
            val score = titleScore(query, title) + channelBonus(title) - junkPenalty(title, query)
            if (score > bestScore) {
                bestScore = score
                best = url
            }
        }
        return best?.takeIf { bestScore > 0.2 }
    }

    private fun words(text: String): Set<String> = text.lowercase()
        .replace(Regex("[^a-z0-9 ]"), " ")
        .split(" ")
        .filter { it.length > 2 && it !in stopWords }
        .toSet()

    private val stopWords =
        setOf("the", "and", "official", "video", "audio", "lyrics", "lyric", "hd", "hq")

    private fun titleScore(query: String, title: String): Double {
        val a = words(query)
        val b = words(title)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return a.count { it in b }.toDouble() / a.size
    }

    private fun channelBonus(title: String): Double = when {
        title.contains("topic", ignoreCase = true) -> 0.25
        title.contains("vevo", ignoreCase = true) -> 0.2
        else -> 0.0
    }

    private fun junkPenalty(title: String, query: String): Double {
        val bad = listOf("cover", "remix", "slowed", "reverb", "8d", "sped up", "nightcore", "instrumental", "karaoke")
        val asked = bad.filter { query.contains(it, ignoreCase = true) }
        return bad.count { title.contains(it, ignoreCase = true) && it !in asked } * 0.2
    }
}

/** NewPipe fetches pages through this. It also carries the user's cookies. */
private class NpDownloader : Downloader() {

    override fun execute(request: Request): Response {
        val headers = LinkedHashMap<String, String>()
        request.headers().forEach { (name, values) ->
            if (values.isNotEmpty()) headers[name] = values.joinToString(",")
        }
        if (headers.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            Sources.cookieFor?.invoke(request.url())?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
        }
        val reply = Net.request(
            method = request.httpMethod(),
            url = request.url(),
            headers = headers,
            body = request.dataToSend(),
            timeoutMs = 25000
        )
        if (reply.code == 429) {
            throw org.schabi.newpipe.extractor.exceptions.ReCaptchaException("The site asked for a captcha", reply.url)
        }
        return Response(reply.code, "", reply.headers, reply.body, reply.url)
    }
}
