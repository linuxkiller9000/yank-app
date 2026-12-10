package com.linuxkiller9000.yank

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object Engine {

    enum class Mode { AUDIO, VIDEO }

    enum class Status { QUEUED, WORKING, SAVED, FAILED }

    class Item(
        val id: Long,
        val url: String,
        val mode: Mode,
        var title: String = "",
        var status: Status = Status.QUEUED,
        var progress: Int = 0,
        var detail: String = "Queued",
        var log: String = "",
        var formatSelector: String? = null,
        var fix: Sites.Fix = Sites.Fix.NONE,
        /** off / english / all for this one download; null means use the setting. */
        var subtitles: String? = null
    )

    private val lock = Any()
    private val items = mutableListOf<Item>()
    private var nextId = 1L
    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)

    private val activeProcesses = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    @Volatile
    var onFinished: (() -> Unit)? = null

    /** One row of the "what can I get from this link" list. */
    data class Choice(
        val label: String,
        val detail: String,
        val formatSelector: String,
        val mode: Mode,
        val sizeBytes: Long?
    )

    fun snapshot(): List<Item> = synchronized(lock) { items.toList() }

    /** Ask the site what it has, once, before anything is queued. */
    private val probeCache = HashMap<String, Pair<Long, List<Choice>>>()

    fun probe(url: String, context: Context? = null): List<Choice> {
        synchronized(lock) {
            val hit = probeCache[url]
            if (hit != null && System.currentTimeMillis() - hit.first < 15 * 60 * 1000L) return hit.second
        }
        // A link read before, even in an earlier session, opens the sheet immediately.
        if (context != null) {
            val saved = readProbeCache(context, url)
            if (saved != null) {
                synchronized(lock) { probeCache[url] = System.currentTimeMillis() to saved }
                return saved
            }
        }
        val fresh = probeUncached(url)
        synchronized(lock) { probeCache[url] = System.currentTimeMillis() to fresh }
        if (context != null && fresh.isNotEmpty()) writeProbeCache(context, url, fresh)
        return fresh
    }

    private const val PROBE_TTL_MS = 12 * 60 * 60 * 1000L
    private const val PROBE_KEEP_MS = 7 * 24 * 60 * 60 * 1000L

    private fun probeFile(context: Context, url: String): File {
        val dir = File(context.cacheDir, "probe").apply { mkdirs() }
        val name = java.security.MessageDigest.getInstance("SHA-1")
            .digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$name.json")
    }

    private fun readProbeCache(context: Context, url: String): List<Choice>? = runCatching {
        val file = probeFile(context, url)
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > PROBE_TTL_MS) {
            if (System.currentTimeMillis() - file.lastModified() > PROBE_KEEP_MS) file.delete()
            return null
        }
        val json = JSONObject(file.readText())
        val array = json.optJSONArray("choices") ?: return null
        val list = mutableListOf<Choice>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            list.add(
                Choice(
                    label = o.optString("label"),
                    detail = o.optString("detail"),
                    formatSelector = o.optString("selector"),
                    mode = if (o.optString("mode") == "VIDEO") Mode.VIDEO else Mode.AUDIO,
                    sizeBytes = o.optLong("size", 0L).takeIf { it > 0 }
                )
            )
        }
        list.ifEmpty { null }
    }.getOrNull()

    private fun writeProbeCache(context: Context, url: String, choices: List<Choice>) = runCatching {
        val array = org.json.JSONArray()
        choices.forEach { c ->
            array.put(
                JSONObject()
                    .put("label", c.label)
                    .put("detail", c.detail)
                    .put("selector", c.formatSelector)
                    .put("mode", c.mode.name)
                    .put("size", c.sizeBytes ?: 0L)
            )
        }
        val dir = File(context.cacheDir, "probe").apply { mkdirs() }
        // Keep the folder from growing without bound.
        dir.listFiles()?.forEach { f ->
            if (System.currentTimeMillis() - f.lastModified() > PROBE_KEEP_MS) f.delete()
        }
        probeFile(context, url).writeText(JSONObject().put("ts", System.currentTimeMillis()).put("choices", array).toString())
    }

    private fun probeUncached(url: String): List<Choice> {
        val request = Runner.Request(url)
        request.addOption("-J")
        request.addOption("--no-playlist")
        request.addOption("--no-warnings")
        val response = Runner.execute(request, "yank-probe-${System.nanoTime()}") { _, _, _ -> }
        if (response.exitCode != 0) return emptyList()
        val raw = response.out ?: return emptyList()
        val start = raw.indexOf('{')
        if (start < 0) return emptyList()
        val json = runCatching { org.json.JSONObject(raw.substring(start)) }.getOrNull() ?: return emptyList()
        val seconds = json.optDouble("duration", 0.0)
        val formats = json.optJSONArray("formats") ?: return emptyList()

        val choices = mutableListOf<Choice>()
        val heights = sortedSetOf<Int>()
        var bestAudioSize = 0L
        var bestAudioAbr = 0.0
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val vcodec = f.optString("vcodec", "none")
            val acodec = f.optString("acodec", "none")
            if (vcodec != "none") {
                val height = f.optInt("height", 0)
                if (height > 0) heights.add(height)
            } else if (acodec != "none") {
                val abr = f.optDouble("abr", 0.0)
                val size = f.optLong("filesize", 0L).takeIf { it > 0 }
                    ?: f.optLong("filesize_approx", 0L).takeIf { it > 0 }
                    ?: if (seconds > 0 && abr > 0) ((abr * 1000 / 8) * seconds).toLong() else 0L
                if (size > bestAudioSize) { bestAudioSize = size; bestAudioAbr = abr }
            }
        }

        heights.sortedDescending().forEach { h ->
            var avcSize = 0L
            var otherSize = 0L
            var otherCodec = ""
            for (i in 0 until formats.length()) {
                val f = formats.optJSONObject(i) ?: continue
                if (f.optInt("height", 0) != h) continue
                val vcodec = f.optString("vcodec", "none")
                if (vcodec == "none") continue
                val size = f.optLong("filesize", 0L).takeIf { it > 0 }
                    ?: f.optLong("filesize_approx", 0L).takeIf { it > 0 } ?: 0L
                if (vcodec.startsWith("avc1")) {
                    if (size > avcSize) avcSize = size
                } else if (size > otherSize) {
                    otherSize = size
                    otherCodec = when {
                        vcodec.startsWith("vp9") || vcodec.startsWith("vp09") -> "VP9"
                        vcodec.startsWith("av01") -> "AV1"
                        else -> "other"
                    }
                }
            }
            val compatible = avcSize > 0
            val videoBytes = if (compatible) avcSize else otherSize
            val total = if (videoBytes > 0) videoBytes + bestAudioSize else 0L
            choices.add(
                Choice(
                    label = "${h}p",
                    detail = buildString {
                        append(if (compatible) "mp4 · H.264" else "mkv · $otherCodec")
                        if (total > 0) append(" · about ").append(Media.humanSize(total))
                    },
                    formatSelector = videoSelector(h.toString()),
                    mode = Mode.VIDEO,
                    sizeBytes = total.takeIf { it > 0 }
                )
            )
        }

        val audioLabel = if (bestAudioAbr > 0) "Audio · about ${bestAudioAbr.toInt()} kbps" else "Audio only"
        choices.add(
            Choice(
                label = "Audio only",
                detail = buildString {
                    append(audioLabel)
                    if (bestAudioSize > 0) append(" · about ").append(Media.humanSize(bestAudioSize))
                },
                formatSelector = "",
                mode = Mode.AUDIO,
                sizeBytes = bestAudioSize.takeIf { it > 0 }
            )
        )
        return choices
    }

    fun isBusy(): Boolean = busy.get()

    fun enqueue(urls: List<String>, mode: Mode): Int {
        var added = 0
        synchronized(lock) {
            urls.forEach { url ->
                val existing = items.firstOrNull { it.url == url }
                if (existing != null && existing.status == Status.FAILED) {
                    existing.status = Status.QUEUED
                    existing.progress = 0
                    existing.detail = "Queued again"
                } else if (existing != null) {
                    // Already queued, running or saved: one item per link, one state.
                } else {
                    items.add(
                        Item(
                            id = nextId++,
                            url = url,
                            mode = if (SiteProfiles.isAudioOnly(url)) Mode.AUDIO else mode,
                            title = Links.serviceLabel(url) + " link",
                            detail = "Queued"
                        )
                    )
                    added++
                }
            }
        }
        notifyChange()
        return added
    }

    fun enqueueChoice(url: String, mode: Mode, formatSelector: String?, subtitles: String? = null): Int {
        synchronized(lock) {
            val existing = items.firstOrNull { it.url == url }
            if (existing != null) {
                existing.formatSelector = formatSelector
                if (subtitles != null) existing.subtitles = subtitles
                if (existing.status == Status.FAILED) {
                    existing.status = Status.QUEUED
                    existing.progress = 0
                    existing.detail = "Queued again"
                }
                notifyChange()
                return 0
            }
            items.add(
                Item(
                    id = nextId++,
                    url = url,
                    mode = mode,
                    title = Links.serviceLabel(url) + " link",
                    detail = "Queued",
                    formatSelector = formatSelector,
                    subtitles = subtitles
                )
            )
        }
        notifyChange()
        return 1
    }

    fun retryFailed() {
        synchronized(lock) {
            items.filter { it.status == Status.FAILED }.forEach {
                it.status = Status.QUEUED
                it.progress = 0
                it.detail = "Queued"
            }
        }
        notifyChange()
    }

    fun removeSaved() {
        synchronized(lock) { items.removeAll { it.status == Status.SAVED } }
        notifyChange()
    }

    fun hasQueued(): Boolean = synchronized(lock) { items.any { it.status == Status.QUEUED } }

    fun cancel() {
        synchronized(activeProcesses) {
            activeProcesses.forEach { runCatching { Runner.destroy(it) } }
            activeProcesses.clear()
        }
        synchronized(lock) {
            items.filter { it.status == Status.QUEUED || it.status == Status.WORKING }.forEach {
                it.status = Status.FAILED
                it.detail = "Cancelled"
            }
        }
        notifyChange()
    }

    fun start(context: Context) {
        if (!busy.compareAndSet(false, true)) return
        val app = context.applicationContext
        Thread {
            try {
                runQueue(app)
            } catch (t: Throwable) {
                // Nothing left to do but let the UI settle.
            } finally {
                busy.set(false)
                main.post { onFinished?.invoke() }
                notifyChange()
            }
        }.start()
    }

    private fun runQueue(context: Context) {
        val prefs = Prefs(context)
        awaitEngine()
        val root = File(context.getExternalFilesDir(null) ?: context.cacheDir, "yank-tmp").apply { mkdirs() }
        // More than one download at a time is a setting, and each one gets its
        // own scratch folder so two merges cannot tread on each other.
        val lanes = prefs.concurrency.coerceIn(1, 3)
        val threads = (1..lanes).map { lane ->
            Thread {
                while (true) {
                    val item = synchronized(lock) { items.firstOrNull { it.status == Status.QUEUED } } ?: break
                    update(item) {
                        it.status = Status.WORKING
                        it.progress = 0
                        it.detail = "Preparing…"
                    }
                    val lane_dir = File(root, "item-${item.id}").apply { mkdirs() }
                    try {
                        downloadOne(context, prefs, lane_dir, item)
                    } catch (t: Throwable) {
                        update(item) {
                            it.status = Status.FAILED
                            it.detail = (t.message ?: "Download failed").take(140)
                        }
                    } finally {
                        runCatching { lane_dir.deleteRecursively() }
                    }
                }
            }.apply { name = "yank-lane-$lane"; start() }
        }
        threads.forEach { runCatching { it.join() } }
    }

    /** The backend unpacks yt-dlp and ffmpeg on a background thread at app start.
     *  A download must not run before that finishes, and must say so while it waits. */
    private fun awaitEngine() {
        val deadline = System.currentTimeMillis() + 90_000
        while (!YankApp.ready && YankApp.initError == null && System.currentTimeMillis() < deadline) {
            synchronized(lock) {
                items.firstOrNull { it.status == Status.QUEUED }?.detail = when {
                    !EnginePack.isReady(YankApp.instance) && EnginePack.state.total > 0 ->
                        "Waiting for the media engine (${EnginePack.state.progress}%)"
                    else -> "Starting the download engine…"
                }
            }
            notifyChange()
            Thread.sleep(400)
        }
        val failure = YankApp.initError
        if (failure != null || !YankApp.ready) {
            val message = failure ?: "The download engine did not start in time."
            synchronized(lock) {
                items.filter { it.status == Status.QUEUED }.forEach {
                    it.status = Status.FAILED
                    it.detail = message.take(140)
                    it.log = message
                }
            }
            notifyChange()
        }
    }

    private fun downloadOne(context: Context, prefs: Prefs, tmp: File, item: Item) {
        var target = item.url
        if (Links.isSpotify(item.url)) {
            update(item) { it.detail = "Looking up the Spotify track…" }
            val query = Links.spotifySearchQuery(item.url)
            if (query.isNullOrBlank()) {
                update(item) {
                    it.status = Status.FAILED
                    it.detail = "Could not read that Spotify link"
                    it.fix = Sites.Fix.NONE
                }
                return
            }
            // Search a handful and pick the closest title: the first result is
            // often a cover, a live version or a sped-up edit.
            update(item) { it.detail = "Finding the right match on YouTube…" }
            target = bestMatch(query) ?: "ytsearch1:$query"
        }

        tmp.listFiles()?.forEach { stale ->
            if (stale.isFile) stale.delete()
        }
        val processId = "yank-${item.id}-${System.nanoTime()}"
        val request = Runner.Request(target)
        val profile = SiteProfiles.forUrl(item.url)
        profile?.userAgent?.let { request.addOption("--user-agent", it) }
        profile?.referer?.let { request.addOption("--referer", it) }
        if (item.mode == Mode.VIDEO) {
            val ffmpeg = ffmpegBinary(context)
            val single = item.formatSelector?.takeIf { it.isNotBlank() }
                ?: videoSelector(prefs.videoQuality)
            if (ffmpeg == null) {
                // No merger on this device: take one stream that already carries
                // both, rather than promising a merge that cannot happen.
                val cap = prefs.videoQuality.toIntOrNull()
                val height = if (cap == null || cap <= 0) "" else "[height<=$cap]"
                request.addOption("-f", "b$height[vcodec^=avc1]/b$height/b")
                update(item) {
                    it.detail = "ffmpeg is missing on this phone, so this is a single-stream video"
                }
            } else {
                request.addOption("-f", profile?.videoSelector ?: single)
                request.addOption("--merge-output-format", "mp4/mkv")
                addSubtitleOptions(request, prefs, item)
            }
        } else {
            request.addOption("-x")
            request.addOption("-f", profile?.audioSelector ?: "bestaudio/best")
            request.addOption("--audio-format", prefs.audioFormat)
            request.addOption(
                "--audio-quality",
                if (prefs.audioQuality == "best") "0" else "${prefs.audioQuality}K"
            )
        }
        request.addOption("--no-playlist")
        val cookies = prefs.cookiesPath
        if (cookies.isNotBlank() && File(cookies).isFile) {
            request.addOption("--cookies", cookies)
        }
        request.addOption("--newline")
        request.addOption("-P", tmp.absolutePath)
        request.addOption("-o", "%(title)s.%(ext)s")
        request.addOption("--print", "before_dl:__YANK_TITLE__%(title)s")

        update(item) { it.detail = "Reading the link…" }
        var response = runRequest(request, processId, item)
        var output = (response.out ?: "") + "\n" + item.log

        // One automatic second chance where a retry genuinely helps: the site
        // rate-limited us, or the quality we asked for is not there.
        if (response.exitCode != 0) {
            val reason = output.lowercase()
            val rateLimited = reason.contains("429") || reason.contains("too many requests")
            val formatGone = reason.contains("requested format is not available") ||
                reason.contains("no video formats found")
            if (rateLimited) {
                update(item) { it.detail = "The site is rate limiting. Waiting 4 seconds, then trying once more." }
                Thread.sleep(4000)
                item.log = ""
                response = runRequest(request, processId, item)
                output = (response.out ?: "") + "\n" + item.log
            } else if (reason.contains("subtitle") && prefs.subtitles != "off") {
                update(item) { it.detail = "Subtitles broke the merge. Downloading without them." }
                val plain = Runner.Request(target)
                plain.addOption("-f", item.formatSelector?.takeIf { it.isNotBlank() }
                    ?: videoSelector(prefs.videoQuality))
                plain.addOption("--merge-output-format", "mp4/mkv")
                plain.addOption("--no-playlist")
                prefs.cookiesPath.takeIf { it.isNotBlank() && File(it).isFile }
                    ?.let { plain.addOption("--cookies", it) }
                plain.addOption("--newline")
                plain.addOption("-P", tmp.absolutePath)
                plain.addOption("-o", "%(title)s.%(ext)s")
                item.log = ""
                response = runRequest(plain, processId, item)
                output = (response.out ?: "") + "\n" + item.log
            } else if (formatGone && item.mode == Mode.VIDEO) {
                update(item) { it.detail = "That quality is gone. Trying the best one left." }
                val relaxed = Runner.Request(target)
                relaxed.addOption("-f", "bv*+ba/b")
                relaxed.addOption("--merge-output-format", "mp4/mkv")
                relaxed.addOption("--no-playlist")
                prefs.cookiesPath.takeIf { it.isNotBlank() && File(it).isFile }
                    ?.let { relaxed.addOption("--cookies", it) }
                relaxed.addOption("--newline")
                relaxed.addOption("-P", tmp.absolutePath)
                relaxed.addOption("-o", "%(title)s.%(ext)s")
                item.log = ""
                response = runRequest(relaxed, processId, item)
                output = (response.out ?: "") + "\n" + item.log
            }
        }
        if (output.contains("has already been downloaded", ignoreCase = true)) {
            update(item) {
                it.status = Status.SAVED
                it.progress = 100
                it.detail = "Already downloaded. The copy you have is untouched."
            }
            return
        }

        if (response.exitCode != 0) {
            val raw = response.out ?: item.log
            update(item) {
                it.status = Status.FAILED
                it.detail = failureDetail(raw, response.exitCode)
                it.fix = Sites.fixFor(raw)
            }
            return
        }

        val produced = newestFile(tmp)
        if (produced == null) {
            update(item) {
                it.status = Status.FAILED
                it.detail = "Finished, but no file was written"
            }
            return
        }

        val inspection = Media.inspect(produced, item.mode == Mode.VIDEO)
        if (!inspection.ok) {
            produced.delete()
            update(item) {
                it.status = Status.FAILED
                it.detail = inspection.reason
            }
            return
        }

        val uri = Media.publish(context, produced, item.mode == Mode.VIDEO, prefs.folderFor(item.mode))
        if (uri == null) {
            update(item) {
                it.status = Status.FAILED
                it.detail = "Downloaded, but could not be added to your library"
            }
            return
        }

        prefs.addHistory(
            HistoryEntry(
                title = item.title.ifBlank { produced.nameWithoutExtension },
                uri = uri.toString(),
                mime = Media.mimeFor(produced.name),
                whenText = SimpleDateFormat("d MMM · HH:mm", Locale.getDefault()).format(Date()),
                sizeText = Media.humanSize(produced.length()),
                video = item.mode == Mode.VIDEO
            )
        )
        produced.delete()
        update(item) {
            it.status = Status.SAVED
            it.progress = 100
            it.detail = "Your file is saved."
        }
    }

    private fun onLine(item: Item, line: String, progress: Float) {
        val clean = line.trim()
        if (clean.isEmpty()) return
        val marker = "__YANK_TITLE__"
        synchronized(lock) {
            val forLog = if (clean.contains(marker)) clean.substringBefore(marker).trim() else clean
            if (forLog.isNotEmpty()) item.log = (item.log + forLog + "\n").takeLast(12000)
        }
        if (clean.contains(marker)) {
            val title = clean.substringAfter(marker).trim()
            if (title.isNotEmpty()) update(item) { it.title = title.take(160) }
            return
        }
        val percent = progress.toInt()
        if (percent in 1..100) {
            update(item) {
                if (percent >= it.progress) it.progress = percent
                // At 100% the transfer is done but yt-dlp is still merging or
                // converting, which has no percentage of its own. Saying
                // "Downloading 100%" there would claim work that is not finished.
                it.detail = when {
                    percent >= 100 -> "Finishing up, merging and converting…"
                    it.mode == Mode.VIDEO -> "Downloading video · $percent%"
                    else -> "Downloading · $percent%"
                }
            }
        }
    }

    /** yt-dlp's format string: mp4 video with m4a audio where possible, capped to the chosen height. */
    /**
     * yt-dlp merges the separate video and audio streams with ffmpeg. If that
     * binary is missing the merge never happens, and what reaches the gallery is
     * a still frame with no duration. So find out before starting.
     */
    fun ffmpegBinary(context: Context): File? = runCatching {
        File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so").takeIf { it.isFile }
    }.getOrNull()

    fun videoSelector(quality: String): String {
        val cap = quality.toIntOrNull()
        val height = if (cap == null || cap <= 0) "" else "[height<=$cap]"
        // H.264 first: AV1 and VP9 inside MP4 are what phones play as a still frame
        // with audio. Only fall back to them when the site has nothing H.264.
        return "bv*$height[vcodec^=avc1]+ba[ext=m4a]/b$height[vcodec^=avc1]/bv*$height[vcodec^=avc1]+ba/b$height"
    }

    /** Subtitles are embedded into the video file, so it stays one file. */
    private fun addSubtitleOptions(request: Runner.Request, prefs: Prefs, item: Item) {
        when (item.subtitles ?: prefs.subtitles) {
            "english" -> {
                request.addOption("--write-subs")
                request.addOption("--write-auto-subs")
                request.addOption("--embed-subs")
                request.addOption("--sub-langs", "en.*,en")
            }
            "all" -> {
                request.addOption("--write-subs")
                request.addOption("--write-auto-subs")
                request.addOption("--embed-subs")
                request.addOption("--sub-langs", "all")
            }
        }
    }

    private fun runRequest(request: Runner.Request, processId: String, item: Item): Runner.Response {
        activeProcesses.add(processId)
        return try {
            Runner.execute(request, processId) { progress, _, line ->
                onLine(item, line, progress)
            }
        } finally {
            activeProcesses.remove(processId)
        }
    }

    /**
     * Ask YouTube for a few candidates and keep the one whose title looks most
     * like what was asked for. Official uploads win, and obvious re-uploads lose.
     */
    private fun bestMatch(query: String): String? {
        val request = Runner.Request("ytsearch5:$query")
        request.addOption("--flat-playlist")
        request.addOption("--no-warnings")
        request.addOption("-J")
        val response = runCatching {
            Runner.execute(request, "yank-match-${System.nanoTime()}") { _, _, _ -> }
        }.getOrNull() ?: return null
        if (response.exitCode != 0) return null
        val entries = runCatching {
            JSONObject(response.out ?: return null).optJSONArray("entries")
        }.getOrNull() ?: return null
        var best: String? = null
        var bestScore = 0.0
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val title = entry.optString("title")
            val id = entry.optString("id")
            val url = entry.optString("url").ifBlank {
                if (id.isNotBlank()) "https://www.youtube.com/watch?v=$id" else ""
            }
            if (url.isBlank() || title.isBlank()) continue
            val score = titleScore(query, title) + channelBonus(title) - junkPenalty(title, query)
            if (score > bestScore) {
                bestScore = score
                best = url
            }
        }
        return best?.takeIf { bestScore > 0.2 }
    }

    private fun words(text: String): Set<String> =
        text.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .split(" ")
            .filter { it.length > 2 && it !in stopWords }
            .toSet()

    private val stopWords = setOf("the", "and", "official", "video", "audio", "lyrics", "lyric", "hd", "hq")

    private fun titleScore(query: String, title: String): Double {
        val a = words(query)
        val b = words(title)
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val overlap = a.count { it in b }.toDouble()
        return overlap / a.size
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

    private fun newestFile(dir: File): File? = dir.listFiles()
        ?.filter { it.isFile && !it.name.startsWith(".") }
        ?.filter { it.extension !in setOf("part", "ytdl", "temp", "tmp") }
        // yt-dlp's per-format pieces look like "Title.f137.mp4": never publish one of those
        ?.filter { !Regex(""".*\.f\d+\.[a-zA-Z0-9]+$""").matches(it.name) }
        ?.maxByOrNull { it.lastModified() }

    private fun failureDetail(output: String, exitCode: Int): String {
        val lines = output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.contains("__YANK_TITLE__") }
            .toList()
        val error = lines.lastOrNull { it.startsWith("ERROR:") }
            ?: lines.lastOrNull { it.contains("Traceback") || it.contains("Error:") }
            ?: lines.lastOrNull { it.startsWith("WARNING:") }
        return when {
            error != null -> Sites.explain(error.removePrefix("ERROR:").removePrefix("WARNING:").trim())
            exitCode != 0 -> "The download failed (exit $exitCode). Tap for the full log."
            else -> "The download failed. Tap for the full log."
        }
    }

    private fun update(item: Item, block: (Item) -> Unit) {
        synchronized(lock) { block(item) }
        notifyChange()
    }

    private fun notifyChange() {
        main.post { EngineBus.listeners.forEach { runCatching { it() } } }
    }
}
