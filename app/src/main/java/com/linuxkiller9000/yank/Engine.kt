package com.linuxkiller9000.yank

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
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
        var formatSelector: String? = null
    )

    private val lock = Any()
    private val items = mutableListOf<Item>()
    private var nextId = 1L
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)

    @Volatile
    private var activeProcess: String? = null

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
    fun probe(url: String): List<Choice> {
        val request = YoutubeDLRequest(url)
        request.addOption("-J")
        request.addOption("--no-playlist")
        request.addOption("--no-warnings")
        val response = YoutubeDL.getInstance().execute(request, "yank-probe-${System.nanoTime()}")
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
            val videoBytes = formats.let { arr ->
                var best = 0L
                for (i in 0 until arr.length()) {
                    val f = arr.optJSONObject(i) ?: continue
                    if (f.optInt("height", 0) != h) continue
                    val size = f.optLong("filesize", 0L).takeIf { it > 0 }
                        ?: f.optLong("filesize_approx", 0L).takeIf { it > 0 } ?: 0L
                    if (size > best) best = size
                }
                best
            }
            val total = if (videoBytes > 0) videoBytes + bestAudioSize else 0L
            choices.add(
                Choice(
                    label = "${h}p",
                    detail = buildString {
                        append("mp4")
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
            val pending = items
                .filter { it.status == Status.QUEUED || it.status == Status.WORKING }
                .map { it.url }
                .toSet()
            urls.forEach { url ->
                if (!pending.contains(url)) {
                    items.add(
                        Item(
                            id = nextId++,
                            url = url,
                            mode = mode,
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

    fun enqueueChoice(url: String, mode: Mode, formatSelector: String?): Int {
        synchronized(lock) {
            items.add(
                Item(
                    id = nextId++,
                    url = url,
                    mode = mode,
                    title = Links.serviceLabel(url) + " link",
                    detail = "Queued",
                    formatSelector = formatSelector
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
        activeProcess?.let { runCatching { YoutubeDL.getInstance().destroyProcessById(it) } }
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
        worker.execute {
            try {
                runQueue(app)
            } catch (t: Throwable) {
                // Nothing left to do but let the UI settle.
            } finally {
                busy.set(false)
                main.post { onFinished?.invoke() }
                notifyChange()
            }
        }
    }

    private fun runQueue(context: Context) {
        val prefs = Prefs(context)
        awaitEngine()
        val tmp = File(context.getExternalFilesDir(null) ?: context.cacheDir, "yank-tmp").apply { mkdirs() }
        while (true) {
            val item = synchronized(lock) { items.firstOrNull { it.status == Status.QUEUED } } ?: break
            update(item) {
                it.status = Status.WORKING
                it.progress = 0
                it.detail = "Preparing…"
            }
            try {
                downloadOne(context, prefs, tmp, item)
            } catch (t: Throwable) {
                update(item) {
                    it.status = Status.FAILED
                    it.detail = (t.message ?: "Download failed").take(140)
                }
            }
        }
    }

    /** The backend unpacks yt-dlp and ffmpeg on a background thread at app start.
     *  A download must not run before that finishes, and must say so while it waits. */
    private fun awaitEngine() {
        val deadline = System.currentTimeMillis() + 90_000
        while (!YankApp.ready && YankApp.initError == null && System.currentTimeMillis() < deadline) {
            synchronized(lock) {
                items.firstOrNull { it.status == Status.QUEUED }?.detail = "Starting the download engine…"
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
                }
                return
            }
            target = "ytsearch1:$query"
        }

        val processId = "yank-${item.id}"
        activeProcess = processId
        val request = YoutubeDLRequest(target)
        if (item.mode == Mode.VIDEO) {
            request.addOption("-f", item.formatSelector?.takeIf { it.isNotBlank() } ?: videoSelector(prefs.videoQuality))
            request.addOption("--merge-output-format", "mp4")
        } else {
            request.addOption("-x")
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
        val response = try {
            YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
                onLine(item, line, progress)
            }
        } finally {
            activeProcess = null
        }

        val output = (response.out ?: "") + "\n" + item.log
        if (output.contains("has already been downloaded", ignoreCase = true)) {
            update(item) {
                it.status = Status.SAVED
                it.progress = 100
                it.detail = "Already downloaded. The copy you have is untouched."
            }
            return
        }

        if (response.exitCode != 0) {
            update(item) {
                it.status = Status.FAILED
                it.detail = failureDetail(response.out, response.exitCode)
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
        synchronized(lock) {
            item.log = (item.log + clean + "\n").takeLast(12000)
        }
        val marker = "__YANK_TITLE__"
        if (clean.contains(marker)) {
            val title = clean.substringAfter(marker).trim()
            if (title.isNotEmpty()) update(item) { it.title = title.take(160) }
            return
        }
        val percent = progress.toInt()
        if (percent in 1..100) {
            update(item) {
                if (percent >= it.progress) it.progress = percent
                it.detail = if (it.mode == Mode.VIDEO) {
                    "Downloading video · $percent%"
                } else {
                    "Downloading · $percent%"
                }
            }
        }
    }

    /** yt-dlp's format string: mp4 video with m4a audio where possible, capped to the chosen height. */
    fun videoSelector(quality: String): String {
        val cap = quality.toIntOrNull()
        return if (cap == null || cap <= 0) {
            "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"
        } else {
            "bv*[height<=$cap][ext=mp4]+ba[ext=m4a]/b[height<=$cap][ext=mp4]/bv*[height<=$cap]+ba/b[height<=$cap]"
        }
    }

    private fun newestFile(dir: File): File? = dir.listFiles()
        ?.filter { it.isFile && !it.name.startsWith(".") }
        ?.maxByOrNull { it.lastModified() }

    private fun failureDetail(output: String, exitCode: Int): String {
        val lines = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val error = lines.lastOrNull { it.startsWith("ERROR:") }
            ?: lines.lastOrNull { it.startsWith("WARNING:") }
            ?: lines.lastOrNull { it.contains("Traceback") || it.contains("Error") }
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
