package com.linuxkiller9000.yank

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * yt-dlp as a library, for the links our own extractors cannot read and for any
 * link where they fail. The library owns the Python bootstrap: its unpacking,
 * its PYTHONHOME, its scratch directories. Nothing here re-implements that.
 *
 * No ffmpeg is shipped, so only single progressive formats are ever selected.
 * yt-dlp is used to extract (--dump-single-json) and, when a format is not a
 * plain ranged URL, to drive our own libaria2c.so. Transfers stay ours: aria2
 * first, the built-in ranged transfer as the floor.
 */
object YtDlp {

    sealed class State {
        data object NotReady : State()
        data class Ready(val version: String) : State()
        data class Broken(val detail: String) : State()
    }

    @Volatile
    var state: State = State.NotReady
        private set

    private val lock = Any()

    /** What the engine is running, for the settings row: the version or the failure. */
    fun describe(): String = when (val s = state) {
        is State.Ready -> if (isOlderThan(s.version, MIN_USEFUL)) {
            "yt-dlp ${s.version} (older than $MIN_USEFUL, which some sites now need)"
        } else {
            "yt-dlp ${s.version}"
        }
        is State.Broken -> "yt-dlp broken: ${s.detail}"
        State.NotReady -> "yt-dlp starting"
    }

    /** Kept so callers with no context (the extractor layer) can still ask the engine. */
    @Volatile
    private var appContext: Context? = null

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * The oldest payload known to read the sites we rely on. A bundled yt-dlp ages: the
     * one in this APK is 2025.11.12, and by December 2026 Instagram answers it with
     * "login required" while a current build reads the same public reel fine. So an old
     * payload updates itself once at start, in the background, and says so if it cannot.
     */
    private const val MIN_USEFUL = "2026.10.21"

    @Volatile
    private var updateTried = false

    internal fun isOlderThan(version: String, floor: String): Boolean {
        fun parts(v: String) = v.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val a = parts(version)
        val b = parts(floor)
        for (i in 0 until maxOf(a.size, b.size)) {
            val left = a.getOrElse(i) { 0 }
            val right = b.getOrElse(i) { 0 }
            if (left != right) return left < right
        }
        return false
    }

    /** True when the bundled payload is too old for some sites and has not been refreshed. */
    @Volatile
    var stale = false
        private set

    /**
     * Pulls a newer payload once per process when the bundled one is too old, and only on
     * a connection he is not paying for by the megabyte. The payload is about 3.1 MB; on
     * mobile data that is his decision, so the settings row offers it as one line and
     * nothing is spent in the background.
     */
    private fun refreshIfStale(context: Context, version: String) {
        if (updateTried || !isOlderThan(version, MIN_USEFUL)) return
        updateTried = true
        stale = true
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        val metered = manager?.let { cm ->
            runCatching { cm.isActiveNetworkMetered }.getOrDefault(true)
        } ?: true
        if (metered) {
            // Not one byte without his say so.
            return
        }
        val before = runCatching { YoutubeDL.version(context.applicationContext) }.getOrNull()
        val result = runCatching {
            YoutubeDL.updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
        }
        val after = runCatching { YoutubeDL.version(context.applicationContext) }.getOrNull()
        if (result.isSuccess && after != null && after != before) {
            stale = isOlderThan(after, MIN_USEFUL)
        }
    }

    /** Test seam: the engine cannot be started in a JVM unit test. */
    internal fun setStateForTest(next: State) {
        state = next
    }

    /** False only once a real probe has failed; not-yet-started is not a failure. */
    fun isAvailable(): Boolean = state !is State.Broken

    /**
     * One link, read by yt-dlp, as the same MediaInfo every other reader produces.
     *
     * Only single-file formats are kept. There is no ffmpeg in this app, so a format
     * whose video and audio arrive separately could never be joined, and offering it
     * would be offering a download that cannot finish.
     */
    fun info(url: String): MediaInfo {
        val context = appContext ?: throw NotAvailable("The engine is not attached yet.")
        return mediaInfoFrom(extract(context, url))
    }

    /** The engine's own JSON as the app's MediaInfo. Pure, so it can be tested. */
    internal fun mediaInfoFrom(dump: String): MediaInfo {
        val json = runCatching { JSONObject(dump) }.getOrElse { t ->
            throw NotAvailable((t.message ?: "yt-dlp did not return readable data").take(200))
        }
        val formats = json.optJSONArray("formats") ?: JSONArray()
        val muxed = mutableListOf<MediaStream>()
        val audioOnly = mutableListOf<MediaStream>()
        for (i in 0 until formats.length()) {
            val format = formats.optJSONObject(i) ?: continue
            // Ranged HTTP goes straight to the transfer. An HLS playlist is fetched
            // piece by piece and remuxed, which is a path this app already has, so it is
            // kept and marked. DASH is not: its audio and video are separate tracks and
            // there is no encoder here to join them.
            val protocol = format.optString("protocol", "")
            val ranged = protocol.startsWith("http")
            val playlist = protocol.startsWith("m3u8")
            if (!ranged && !playlist) continue
            val link = format.optString("url", "")
            if (!link.startsWith("http")) continue
            // yt-dlp leaves vcodec and acodec null for some progressive files (Instagram
            // does this), while the file plainly has both tracks. Its own video_ext and
            // audio_ext fields still say what is inside, so those decide when the codec
            // names are missing.
            val vcodecRaw = format.optString("vcodec", "none").ifBlank { "none" }
            val acodecRaw = format.optString("acodec", "none").ifBlank { "none" }
            val videoExt = format.optString("video_ext", "").ifBlank { "none" }
            val audioExt = format.optString("audio_ext", "").ifBlank { "none" }
            val hasVideo = vcodecRaw != "none" || videoExt != "none"
            val hasAudio = acodecRaw != "none" || audioExt != "none"
            val vcodec = if (vcodecRaw == "none" && videoExt != "none") "unknown" else vcodecRaw
            val acodec = if (acodecRaw == "none" && audioExt != "none") "unknown" else acodecRaw
            val ext = format.optString("ext", "mp4")
            val size = format.optLong("filesize", 0L).takeIf { it > 0L }
                ?: format.optLong("filesize_approx", 0L).takeIf { it > 0L }
            val headers = runCatching {
                val raw = format.optJSONObject("http_headers") ?: JSONObject()
                raw.keys().asSequence().associateWith { raw.optString(it) }
            }.getOrDefault(emptyMap())
            val height = format.optInt("height", 0)
            val tbr = format.optDouble("tbr", 0.0).toInt()
            val abr = format.optDouble("abr", 0.0).toInt()
            // A progressive mp4 that yt-dlp labelled with neither codec still carries both
            // tracks in practice (Instagram does exactly this), so an unlabelled video
            // format is treated as one file with the sound inside rather than dropped.
            val looksMuxed = hasVideo && (hasAudio || (vcodecRaw == "none" && audioExt == "none"))
            when {
                looksMuxed -> muxed.add(
                    MediaStream(link, MediaStream.Kind.MUXED, height, codecOf(vcodec), ext, tbr, size, playlist, emptyList(), headers)
                )
                !hasVideo && hasAudio -> audioOnly.add(
                    MediaStream(link, MediaStream.Kind.AUDIO, 0, codecOf(acodec), ext, if (abr > 0) abr else tbr, size, playlist, emptyList(), headers)
                )
            }
        }
        if (muxed.isEmpty() && audioOnly.isEmpty()) {
            throw NotAvailable(
                "yt-dlp found only formats that need a separate video and audio join, and Yank ships no encoder for that."
            )
        }
        // One row per resolution: keep the best of each, biggest first.
        val bestPerHeight = muxed.groupBy { it.height }
            .map { (_, same) -> same.maxByOrNull { it.bitrateKbps } ?: same.first() }
            .sortedByDescending { it.height }
        val audio = audioOnly.groupBy { it.ext }.map { (_, same) -> same.maxByOrNull { it.bitrateKbps } ?: same.first() }
        return MediaInfo(
            title = json.optString("title").ifBlank { "Yank download" },
            uploader = json.optString("uploader").ifBlank { json.optString("channel") },
            durationSec = json.optLong("duration", 0L),
            streams = bestPerHeight + audio,
            subtitles = emptyList(),
            site = "yt-dlp"
        )
    }

    private fun codecOf(name: String): String = when {
        name.startsWith("avc") || name.startsWith("h264") -> "avc"
        name.startsWith("hev") || name.startsWith("hvc") || name.startsWith("h265") -> "hevc"
        name.startsWith("vp09") || name.startsWith("vp9") -> "vp9"
        name.startsWith("av01") || name.startsWith("av1") -> "av01"
        name.startsWith("mp4a") || name.contains("aac") -> "aac"
        name.startsWith("opus") -> "opus"
        else -> name.take(8)
    }

    /**
     * Starts the engine and proves it works. A bare init() only unpacks files; the
     * real check is running the binary with --version, which exercises python, the
     * zipapp, PYTHONHOME, LD_LIBRARY_PATH and the certificate bundle with no network.
     */
    fun ensureReady(context: Context): State {
        (state as? State.Ready)?.let { return it }
        synchronized(lock) {
            (state as? State.Ready)?.let { return it }
            val checked = try {
                YoutubeDL.init(context.applicationContext)
                fun probeVersion(): Pair<Int, String> {
                    val request = YoutubeDLRequest(emptyList<String>()).addOption("--version")
                    val response = YoutubeDL.execute(request)
                    val version = response.out.lineSequence().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
                    return response.exitCode to version
                }
                var (code, version) = probeVersion()
                if (code == 0 && version.isNotEmpty() && isOlderThan(version, MIN_USEFUL)) {
                    // A year-old payload cannot read Instagram any more; try once to get a
                    // current one before declaring the engine ready.
                    refreshIfStale(context.applicationContext, version)
                    val after = runCatching { probeVersion() }.getOrNull()
                    if (after != null && after.first == 0 && after.second.isNotEmpty()) {
                        code = after.first
                        version = after.second
                    }
                }
                if (code != 0 || version.isEmpty()) {
                    State.Broken("yt-dlp printed no version".take(200))
                } else {
                    State.Ready(version)
                }
            } catch (t: Throwable) {
                State.Broken((t.message ?: t.javaClass.simpleName).take(200))
            }
            state = checked
            return checked
        }
    }

    /** The engine's own yt-dlp build tag once it has updated itself, or null. */
    fun updatedVersion(context: Context): String? = runCatching {
        YoutubeDL.version(context.applicationContext)
    }.getOrNull()

    /**
     * Pulls the site's own metadata without downloading anything: one process, no
     * file written. The caller takes a format's url and http_headers from it and
     * hands them to the existing transfer.
     */
    /**
     * A search, run by the engine itself: ytsearch for YouTube, scsearch for SoundCloud.
     *
     * The native extractor's search path calls URLEncoder.encode(String, Charset), which
     * only exists from Android 13, so on his phone every search threw NoSuchMethodError
     * before it reached the network. The engine has no such problem, and it is already
     * here, so searching goes through it and the native extractor keeps doing what it is
     * good at: reading a page it was given.
     */
    fun search(context: Context, source: String, query: String, limit: Int = 8): List<Triple<String, String, String>> {
        val prefix = when (source) {
            "SoundCloud" -> "scsearch"
            "YouTube Music" -> "ytsearch"
            else -> "ytsearch"
        }
        val request = YoutubeDLRequest("$prefix$limit:$query")
            .addOption("--flat-playlist")
            .addOption("--dump-single-json")
            .addOption("--no-warnings")
            .addOption("--no-progress")
            .addOption("--socket-timeout", "15")
        val dump = try {
            requireReady(context)
            YoutubeDL.execute(request).out
        } catch (t: Throwable) {
            throw NotAvailable((t.message ?: "the engine could not search").take(200))
        }
        return searchResultsFrom(dump)
    }

    /** The engine's flat search JSON as (url, title, uploader). Pure, so it can be tested. */
    internal fun searchResultsFrom(dump: String): List<Triple<String, String, String>> {
        val json = runCatching { JSONObject(dump) }.getOrNull() ?: return emptyList()
        val entries = json.optJSONArray("entries") ?: return emptyList()
        val out = mutableListOf<Triple<String, String, String>>()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val raw = entry.optString("url").ifBlank { entry.optString("webpage_url") }
            val id = entry.optString("id")
            val url = when {
                raw.startsWith("http") -> raw
                id.isNotBlank() -> "https://www.youtube.com/watch?v=$id"
                else -> continue
            }
            val title = entry.optString("title").ifBlank { entry.optString("name") }
            val uploader = entry.optString("uploader").ifBlank { entry.optString("channel") }
                .ifBlank { entry.optString("uploader_id") }
            out.add(Triple(url, title, uploader))
        }
        return out
    }

    fun extract(context: Context, url: String): String {
        requireReady(context)
        val request = YoutubeDLRequest(url)
            .addOption("--dump-single-json")
            .addOption("--no-playlist")
            .addOption("--no-warnings")
            .addOption("--no-progress")
            .addOption("--socket-timeout", "15")
        return try {
            YoutubeDL.execute(request).out
        } catch (t: Throwable) {
            // The library throws with stderr as the message: that text is the reason.
            throw NotAvailable((t.message ?: "yt-dlp could not read that link").take(200))
        }
    }

    /**
     * The fallback: yt-dlp drives our own aria2c. Only for a format that is not a
     * plain ranged URL. One format, never a merge, because there is no ffmpeg.
     */
    fun download(
        context: Context,
        url: String,
        formatId: String?,
        dir: File,
        processId: String,
        onProgress: (Float, Long, String) -> Unit,
        cancelled: () -> Boolean
    ): File {
        requireReady(context)
        dir.mkdirs()
        val request = YoutubeDLRequest(url)
            .addOption("--no-playlist")
            .addOption("--no-mtime")
            .addOption("--newline")
            .addOption("--no-warnings")
            .addOption("--paths", dir.absolutePath)
            .addOption("-o", "%(title).120B.%(ext)s")
            .addOption("--downloader", "libaria2c.so")
            .addOption(
                "--progress-template",
                "download:YANK %(progress.downloaded_bytes)s %(progress.total_bytes_estimate)s %(progress.speed)s %(progress.eta)s"
            )
            .addOption("--print", "after_move:%(filepath)s")
        if (!formatId.isNullOrBlank()) request.addOption("-f", formatId)
        var lastLine = ""
        try {
            YoutubeDL.execute(request, processId) { _, eta, line ->
                lastLine = line ?: ""
                val parsed = parseProgress(lastLine)
                if (parsed != null) onProgress(parsed.first, eta, lastLine) else onProgress(-1f, eta, lastLine)
            }
        } catch (t: Throwable) {
            if (cancelled()) throw Net.Cancelled()
            throw NotAvailable((t.message ?: "yt-dlp could not download that link").take(200))
        }
        if (cancelled()) throw Net.Cancelled()
        val files = dir.listFiles()?.filter { it.isFile && it.length() > 0 } ?: emptyList()
        if (files.isEmpty()) throw NotAvailable(lastLine.ifBlank { "yt-dlp finished without a file." }.take(200))
        return files.maxByOrNull { it.length() }!!
    }

    /** Kills a running yt-dlp and its children, by the id the run was started with. */
    fun cancel(processId: String) {
        runCatching { YoutubeDL.destroyProcessById(processId) }
    }

    /** "YANK <done> <total> <speed> <eta>" to a percentage. */
    internal fun parseProgress(line: String): Pair<Float, Long>? {
        if (!line.startsWith("YANK ")) return null
        val parts = line.removePrefix("YANK ").trim().split(' ')
        val done = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val total = parts.getOrNull(1)?.toLongOrNull() ?: return null
        if (total <= 0) return null
        val percent = (done.toDouble() / total * 100.0).toFloat().coerceIn(0f, 100f)
        return percent to total
    }

    private fun requireReady(context: Context) {
        val s = ensureReady(context)
        if (s is State.Broken) throw NotAvailable("yt-dlp did not start: ${s.detail}")
    }
}
