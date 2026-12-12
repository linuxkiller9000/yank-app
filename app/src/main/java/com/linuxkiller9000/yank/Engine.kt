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

    @Volatile
    var onFinished: (() -> Unit)? = null

    /** One row of the "what can I get from this link" list. */
    data class Choice(
        val label: String,
        val detail: String,
        val formatSelector: String,
        val mode: Mode,
        val sizeBytes: Long?,
        /** The row the sheet offers first: the best one that fits a phone. */
        val suggested: Boolean = false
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

    /**
     * The choices, and the reason when there are none. A screen that gets an empty
     * list must never quietly download something instead: it has to say why.
     */
    fun probeExplained(url: String, context: Context? = null): Pair<List<Choice>, String?> {
        val choices = probe(url, context)
        if (choices.isNotEmpty()) return choices to null
        val why = runCatching {
            val audioOnly = SiteProfiles.isAudioOnly(url)
            val options = Native.options(url, audioOnly)
            if (options.isEmpty()) "This link offered no formats Yank can use." else "This link offered no formats Yank can use."
        }.getOrElse { t -> t.message ?: "This link could not be read." }
        return emptyList<Choice>() to why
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
        // A link no reader covers is not worth a network round-trip: it goes
        // straight to the row, where the router's own sentence explains it.
        if (Router.route(url).path == Router.Path.UNSUPPORTED) return emptyList()
        return runCatching {
            val audioOnly = SiteProfiles.isAudioOnly(url)
            val options = Native.options(url, audioOnly)
            val suggestAt = suggestedIndex(options, audioOnly)
            options.mapIndexed { index, option ->
                Choice(
                    label = option.label,
                    detail = option.detail,
                    formatSelector = option.selector,
                    mode = if (option.video) Mode.VIDEO else Mode.AUDIO,
                    sizeBytes = option.sizeBytes,
                    suggested = index == suggestAt
                )
            }
        }.getOrDefault(emptyList())
    }

    /**
     * The row worth offering first: for a video, the highest resolution at 1080p or
     * below with a known size, falling back to the highest that exists; for audio,
     * the first audio row. A resolution nobody can size is not suggested.
     */
    internal fun suggestedIndex(options: List<Option>, audioOnly: Boolean): Int {
        if (options.isEmpty()) return -1
        if (audioOnly) return options.indexOfFirst { !it.video }
        val video = options.withIndex().filter { it.value.video }
        val atMost1080 = video.filter { heightOf(it.value.label) in 1..1080 }
        val pool = atMost1080.ifEmpty { video }
        return pool.firstOrNull { it.value.sizeBytes != null }?.index
            ?: pool.firstOrNull()?.index
            ?: -1
    }

    private fun heightOf(label: String): Int =
        label.removeSuffix("p").toIntOrNull() ?: 0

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

    /**
     * Queue links when nobody picked a format: each link's own suggested row decides
     * what it becomes, and the destination follows that row. A link whose formats we
     * cannot read yet still goes in, and the run says why on the row.
     */
    fun enqueueAuto(urls: List<String>, context: Context? = null): Int {
        var added = 0
        urls.forEach { url ->
            val choices = runCatching { probe(url, context) }.getOrDefault(emptyList())
            val pick = choices.firstOrNull { it.suggested } ?: choices.firstOrNull()
            added += if (pick != null) {
                enqueueChoice(url, pick.mode, pick.formatSelector)
            } else {
                enqueueChoice(url, if (SiteProfiles.isAudioOnly(url)) Mode.AUDIO else Mode.VIDEO, null)
            }
        }
        return added
    }

    fun enqueueChoice(url: String, mode: Mode, formatSelector: String?, subtitles: String? = null): Int {
        synchronized(lock) {
            // Only an item that is still waiting or running is updated in place. Anything
            // already finished is a new download: pasting the same link again with a
            // different format has to do something, and doing nothing silently is the
            // worst possible answer.
            val existing = items.firstOrNull {
                it.url == url && (it.status == Status.QUEUED || it.status == Status.WORKING)
            }
            if (existing != null) {
                existing.formatSelector = formatSelector
                if (subtitles != null) existing.subtitles = subtitles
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

    /**
     * Stop one download, because he asked for that one to stop.
     *
     * Nothing else stops: a queued item is simply marked stopped and never started, and a
     * running one is interrupted through the same cancel flag its transfer already checks.
     * No timer and no policy ever does this on its own.
     */
    fun stop(id: Long): Boolean {
        var found = false
        synchronized(lock) {
            items.firstOrNull { it.id == id }?.let { item ->
                when (item.status) {
                    Status.QUEUED -> {
                        item.status = Status.FAILED
                        item.detail = "Stopped"
                        found = true
                    }
                    Status.WORKING -> {
                        Native.cancelRequested = true
                        item.detail = "Stopping…"
                        found = true
                    }
                    else -> Unit
                }
            }
        }
        if (found) notifyChange()
        return found
    }

    /** Queue one failed item again, from its own dialog rather than a bulk button. */
    fun retry(id: Long): Boolean {
        var found = false
        synchronized(lock) {
            items.firstOrNull { it.id == id && it.status == Status.FAILED }?.let {
                it.status = Status.QUEUED
                it.progress = 0
                it.detail = "Queued again"
                found = true
            }
        }
        if (found) notifyChange()
        return found
    }

    fun removeSaved() {
        synchronized(lock) { items.removeAll { it.status == Status.SAVED } }
        notifyChange()
    }

    fun hasQueued(): Boolean = synchronized(lock) { items.any { it.status == Status.QUEUED } }

    fun cancel() {
        Native.cancelRequested = true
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
                    var finished = false
                    try {
                        downloadOne(context, prefs, lane_dir, item)
                        finished = true
                    } catch (t: Throwable) {
                        update(item) {
                            it.status = Status.FAILED
                            it.detail = (t.message ?: "Download failed").take(140)
                        }
                    } finally {
                        // A failed lane keeps its partial file and resume state, which
                        // is the whole point of a retry. Only a finished one is cleared.
                        if (finished) runCatching { lane_dir.deleteRecursively() }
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
                    !YankApp.ready && YankApp.initError == null -> "Starting the download engine…"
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
        // Whatever is already in the lane is a partial download from an earlier
        // attempt at this same item, and it is what a retry resumes from.
        val listener = Native.Listener(
            onTitle = { title -> update(item) { it.title = title.take(160) } },
            onDetail = { text -> update(item) { it.detail = text.take(140) } },
            onProgress = { percent -> update(item) { if (percent >= it.progress) it.progress = percent } }
        )
        val result = try {
            Native.run(
                context = context,
                prefs = prefs,
                url = item.url,
                wantVideo = item.mode == Mode.VIDEO,
                selector = item.formatSelector,
                subtitles = item.subtitles,
                tmp = tmp,
                listener = listener
            )
        } catch (t: Net.Cancelled) {
            update(item) {
                it.status = Status.FAILED
                it.detail = "Cancelled"
            }
            return
        } catch (t: NotAvailable) {
            val raw = t.message ?: "This link could not be read"
            val route = Native.lastRoute
            update(item) {
                it.status = Status.FAILED
                it.detail = raw.take(140)
                it.fix = Sites.fixFor(raw)
                // The mode is part of the evidence: the same link fails differently in
                // audio and in video, and a log without it has misled us once already.
                it.log = buildString {
                    append(raw)
                    t.trail?.takeIf { it.isNotBlank() }?.let { append("\n").append(it) }
                    if (t.routeRan && route.isNotBlank()) append("\n(route: ").append(route).append(")")
                }
            }
            return
        } catch (t: Throwable) {
            val raw = t.message ?: "Download failed"
            val path = Native.lastPath
            val route = Native.lastRoute
            update(item) {
                it.status = Status.FAILED
                val explained = Sites.explain(raw)
                it.detail = (if (path.isNotBlank()) "$explained · $path" else explained).take(140)
                it.fix = Sites.fixFor(raw)
                it.log = buildString {
                    append(raw)
                    if (route.isNotBlank()) append("\n(route: ").append(route).append(")")
                    if (path.isNotBlank()) append("\n(transfer: ").append(path).append(")")
                }
            }
            return
        }

        val produced = result.file
        if (result.image) {
            // A picture is not probed for a video track: it goes to the gallery's own place.
            val picture = Media.publishImage(context, produced)
            produced.delete()
            if (picture == null) {
                update(item) {
                    it.status = Status.FAILED
                    it.detail = "The picture downloaded, but could not be added to the gallery"
                }
                return
            }
            update(item) {
                it.status = Status.SAVED
                it.progress = 100
                it.detail = "Saved to Pictures/Yank"
            }
            return
        }
        // A WebM is what some sources hand out when nothing else is left, and MP4 is what
        // he asked for, so it is converted here, before anything reaches the gallery. If
        // the conversion fails he gets the reason, not a file his player will not open.
        val finished = if (produced.name.endsWith(".webm", ignoreCase = true)) {
            update(item) { it.detail = "Converting to MP4…" }
            val converted = runCatching {
                if (item.mode == Mode.VIDEO) {
                    Transcode.webmToMp4(produced, tmp) { percent, message ->
                        update(item) { it.detail = "$message $percent%" }
                    }
                } else {
                    Transcode.webmToM4a(produced, tmp) { percent, message ->
                        update(item) { it.detail = "$message $percent%" }
                    }
                }
            }
            converted.getOrElse { failure ->
                produced.delete()
                update(item) {
                    it.status = Status.FAILED
                    it.detail = ("The download arrived as WebM and could not be converted: " +
                        (failure.message ?: "no reason given")).take(140)
                    it.log = "conversion failed: ${failure.message ?: failure.javaClass.simpleName}"
                }
                return
            }
        } else {
            produced
        }

        val inspection = Media.inspect(finished, item.mode == Mode.VIDEO)
        if (!inspection.ok) {
            finished.delete()
            if (finished != produced) produced.delete()
            update(item) {
                it.status = Status.FAILED
                it.detail = inspection.reason
                // The transfer record is the evidence: which URL, what came back, and the
                // first bytes of it, so a failure like this can be reported, not described.
                it.log = Native.lastTransfer
            }
            return
        }

        val uri = Media.publish(context, finished, item.mode == Mode.VIDEO, prefs.folderFor(item.mode))
        if (uri == null) {
            update(item) {
                it.status = Status.FAILED
                it.detail = "Downloaded, but could not be added to your library"
            }
            return
        }
        result.sidecars.forEach { sidecar ->
            runCatching { Media.publishText(context, sidecar, prefs.folderFor(item.mode)) }
            sidecar.delete()
        }

        prefs.addHistory(
            HistoryEntry(
                title = item.title.ifBlank { finished.nameWithoutExtension },
                uri = uri.toString(),
                mime = Media.mimeFor(finished.name),
                whenText = SimpleDateFormat("d MMM \u00b7 HH:mm", Locale.getDefault()).format(Date()),
                sizeText = Media.humanSize(finished.length()),
                video = item.mode == Mode.VIDEO,
                detail = item.detail,
                log = buildString {
                    append(item.title.ifBlank { finished.nameWithoutExtension })
                    append("\n").append(item.url)
                    append("\n").append(if (item.mode == Mode.VIDEO) "video" else "audio")
                    if (item.formatSelector != null) append(" · ").append(item.formatSelector)
                    if (item.subtitles != null) append(" · subtitles ").append(item.subtitles)
                    append("\n").append(item.detail)
                    if (item.log.isNotBlank()) append("\n").append(item.log)
                    append("\n").append(uri)
                }
            )
        )
        if (finished != produced) produced.delete()
        finished.delete()
        update(item) {
            it.status = Status.SAVED
            it.progress = 100
            // The engine stays on the row: which transfer ran is not a detail to drop.
            val engine = Native.lastPath
            it.detail = if (engine.isNotBlank()) "Saved · $engine" else "Your file is saved."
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
