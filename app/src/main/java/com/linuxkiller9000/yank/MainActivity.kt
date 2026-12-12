package com.linuxkiller9000.yank

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var queueList: LinearLayout
    private val historyAdapter = HistoryAdapter({ openEntry(it) }, { copyHistory(it) })

    private var pendingClipboard: String? = null

    private lateinit var pageQueue: View
    private lateinit var pageHistory: View
    private lateinit var folderPath: TextView
    private lateinit var linksInput: EditText
    private lateinit var clipboardRow: LinearLayout
    private lateinit var clipboardText: TextView
    private lateinit var readRow: LinearLayout
    private lateinit var readText: TextView
    private lateinit var engineRow: LinearLayout
    private lateinit var engineText: TextView
    private lateinit var engineProgress: ProgressBar
    private lateinit var engineAction: TextView
    private lateinit var itemCount: TextView
    private lateinit var progressLabel: TextView
    private lateinit var overallProgress: ProgressBar
    private lateinit var queueEmpty: View
    private lateinit var historyEmpty: View
    private lateinit var navQueue: LinearLayout
    private lateinit var navHistory: LinearLayout
    private lateinit var navQueueIcon: ImageView
    private lateinit var navQueueLabel: TextView
    private lateinit var navHistoryIcon: ImageView
    private lateinit var navHistoryLabel: TextView
    private lateinit var themeToggle: ImageButton
    private var pendingUpdate: UpdateChecker.Release? = null
    private var resumeInstallAfterPermission = false

    private val refreshListener: () -> Unit = { refresh() }

    private val updateListener: () -> Unit = { renderUpdate() }

    private val engineListener: () -> Unit = { renderEngine() }

    private val pickCookies = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCookies(uri)
    }

    private val siteLogin = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            toast(prefs.cookiesLabel.ifBlank { "Cookies saved." })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = Prefs(this)
        AppCompatDelegate.setDefaultNightMode(
            if (prefs.darkTheme) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bind()
        renderFolders()
        showPage(0)
        handleIntent(intent)
        refresh()
        UpdateBus.listeners.add(updateListener)
        restoreReadyUpdate()
        renderUpdate()
        EngineUpdater.listeners.add(engineListener)
        renderEngine()
        checkForUpdates(false)
    }

    private fun bind() {
        pageQueue = findViewById(R.id.page_queue)
        pageHistory = findViewById(R.id.page_history)
        folderPath = findViewById(R.id.folder_path)
        linksInput = findViewById(R.id.links_input)
        clipboardRow = findViewById(R.id.clipboard_row)
        clipboardText = findViewById(R.id.clipboard_text)
        readRow = findViewById(R.id.read_row)
        readText = findViewById(R.id.read_text)
        engineRow = findViewById(R.id.engine_row)
        engineText = findViewById(R.id.engine_text)
        engineProgress = findViewById(R.id.engine_progress)
        engineAction = findViewById(R.id.engine_action)
        engineRow.setOnClickListener {
            if (!YankApp.ready) {
                startEngine()
                return@setOnClickListener
            }
            if (EngineUpdater.state.phase == EngineUpdater.Phase.FAILED ||
                EngineUpdater.state.phase == EngineUpdater.Phase.CURRENT ||
                EngineUpdater.state.phase == EngineUpdater.Phase.UPDATED
            ) {
                EngineUpdater.run(this, prefs)
            }
        }
        itemCount = findViewById(R.id.item_count)
        progressLabel = findViewById(R.id.progress_label)
        overallProgress = findViewById(R.id.overall_progress)
        queueEmpty = findViewById(R.id.queue_empty)
        historyEmpty = findViewById(R.id.history_empty)
        navQueue = findViewById(R.id.nav_queue)
        navHistory = findViewById(R.id.nav_history)
        navQueueIcon = findViewById(R.id.nav_queue_icon)
        navQueueLabel = findViewById(R.id.nav_queue_label)
        navHistoryIcon = findViewById(R.id.nav_history_icon)
        navHistoryLabel = findViewById(R.id.nav_history_label)
        themeToggle = findViewById(R.id.theme_toggle)

        queueList = findViewById(R.id.queue_list)

        val historyList: RecyclerView = findViewById(R.id.history_list)
        historyList.layoutManager = LinearLayoutManager(this)
        historyList.adapter = historyAdapter

        findViewById<View>(R.id.start_button).setOnClickListener { startDownloads() }
        findViewById<View>(R.id.retry_failed).setOnClickListener { retryFailed() }
        findViewById<View>(R.id.browse_button).setOnClickListener { chooseFolder() }
        findViewById<View>(R.id.clear_links).setOnClickListener {
            linksInput.setText("")
            pendingClipboard = null
            clipboardRow.visibility = View.GONE
        }
        findViewById<View>(R.id.clipboard_add).setOnClickListener { addClipboardLink() }
        findViewById<View>(R.id.settings_button).setOnClickListener { showSettings() }
        themeToggle.setOnClickListener { toggleTheme() }
        themeToggle.setImageResource(if (prefs.darkTheme) R.drawable.ic_sun else R.drawable.ic_moon)

        findViewById<View>(R.id.update_install).setOnClickListener { installUpdate() }
        findViewById<View>(R.id.update_skip).setOnClickListener { skipUpdate() }
        findViewById<View>(R.id.channel_badge).visibility =
            if (UpdateChecker.isSnapshotBuild(this)) View.VISIBLE else View.GONE
        navQueue.setOnClickListener { showPage(0) }
        navHistory.setOnClickListener { showPage(1) }
    }

    /**
     * There is no audio-or-video switch any more: the format sheet is where the choice
     * is made, and the row picked decides where the file goes. This only says where
     * each kind lands.
     */
    private fun renderFolders() {
        folderPath.text = prefs.audioFolder + " · " + prefs.videoFolder
    }

    private fun showPage(index: Int) {
        pageQueue.visibility = if (index == 0) View.VISIBLE else View.GONE
        pageHistory.visibility = if (index == 1) View.VISIBLE else View.GONE
        val accent = ContextCompat.getColor(this, R.color.accent)
        val onAccent = ContextCompat.getColor(this, R.color.on_accent)
        val idle = ContextCompat.getColor(this, R.color.text_secondary)
        navQueue.setBackgroundResource(if (index == 0) R.drawable.bg_nav_active else R.drawable.bg_nav_item)
        navHistory.setBackgroundResource(if (index == 1) R.drawable.bg_nav_active else R.drawable.bg_nav_item)
        navQueueLabel.setTextColor(if (index == 0) onAccent else idle)
        navHistoryLabel.setTextColor(if (index == 1) onAccent else idle)
        navQueueIcon.setColorFilter(if (index == 0) onAccent else idle)
        navHistoryIcon.setColorFilter(if (index == 1) onAccent else idle)
        if (index == 1) refresh()
    }

    private fun renderEngine() {
        // The engine library starts itself; the row only reports whether it came up.
        if (!YankApp.ready) {
            engineRow.visibility = View.VISIBLE
            val error = YankApp.initError
            engineText.text = error ?: "Starting the download engine…"
            engineProgress.visibility = if (error == null) View.VISIBLE else View.GONE
            engineAction.visibility = if (error == null) View.GONE else View.VISIBLE
            engineAction.text = "Retry"
            return
        }
        val state = EngineUpdater.state
        val show = state.phase != EngineUpdater.Phase.IDLE
        engineRow.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        engineText.text = state.text
        val busy = state.phase == EngineUpdater.Phase.CHECKING || state.phase == EngineUpdater.Phase.UPDATING
        engineProgress.visibility = if (busy) View.VISIBLE else View.GONE
        engineAction.visibility = if (!busy) View.VISIBLE else View.GONE
        engineAction.text = if (state.phase == EngineUpdater.Phase.FAILED) "Retry" else "Check again"
    }

    private fun refresh() {
        // Newest first: the thing he just started is the thing he needs to see, and a
        // failure at the top is a log he can reach.
        val queue = Engine.snapshot().asReversed()
        QueueRows.render(
            queueList,
            queue,
            { item -> showItemDetails(item) },
            { item -> fixItem(item) },
            { item -> stopItem(item) }
        )
        val saved = queue.count { it.status == Engine.Status.SAVED }
        val failed = queue.count { it.status == Engine.Status.FAILED }
        itemCount.text = if (queue.size == 1) "1 ITEM" else "${queue.size} ITEMS"
        queueEmpty.visibility = if (queue.isEmpty()) View.VISIBLE else View.GONE
        val working = queue.firstOrNull { it.status == Engine.Status.WORKING }
        overallProgress.progress = when {
            working != null -> working.progress
            queue.isNotEmpty() && saved == queue.size -> 100
            else -> 0
        }
        progressLabel.text = when {
            working != null -> "${working.progress}% · ${working.title.take(30)}"
            queue.isEmpty() -> getString(R.string.ready_when_you_are)
            failed > 0 && saved + failed == queue.size -> "$failed failed"
            saved == queue.size -> "All saved"
            else -> getString(R.string.ready_when_you_are)
        }
        val history = prefs.history()
        historyAdapter.submit(history)
        historyEmpty.visibility = if (history.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun startDownloads() {
        val urls = Links.extract(linksInput.text.toString())
        if (urls.isEmpty()) {
            toast("Paste a link first.")
            return
        }
        val initError = YankApp.initError
        if (initError != null) {
            toast("The download engine could not start: $initError")
            return
        }
        if (!YankApp.ready) {
            toast("The engine is still starting. One second.")
            return
        }
        if (urls.size == 1 && !Links.isSpotify(urls.first())) {
            resolveThenQueue(urls.first())
            return
        }
        val added = Engine.enqueueAuto(urls, this)
        if (added == 0) {
            toast("Those links are already queued.")
            return
        }
        linksInput.setText("")
        pendingClipboard = null
        clipboardRow.visibility = View.GONE
        ensureNotificationPermission()
        DownloadService.start(this)
        refresh()
    }

    /** Ask the site what it can give, show the choices, queue the one that was picked. */
    private fun resolveThenQueue(link: String) {
        // Sites with one sensible answer skip the sheet entirely: the question
        // would only be a delay between the tap and the download.
        if (SiteProfiles.forUrl(link)?.singleChoice == true) {
            queueDirect(link)
            return
        }
        // No modal here: reading a link is a background step, so the row says so
        // and the rest of the screen stays usable.
        readRow.visibility = View.VISIBLE
        readText.text = "Reading the link…"
        Thread {
            val explained = try {
                Engine.probeExplained(link, this@MainActivity)
            } catch (t: Throwable) {
                emptyList<Engine.Choice>() to (t.message ?: "This link could not be read.")
            }
            val choices = explained.first
            val reason = explained.second
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                readRow.visibility = View.GONE
                if (choices.isEmpty()) {
                    // Nothing to choose from is a failure, not a decision: say what came
                    // back and let him retry. Yank does not pick for him.
                    AlertDialog.Builder(this)
                        .setTitle("Nothing to pick from")
                        .setMessage(reason ?: "This link offered nothing Yank could read.")
                        .setPositiveButton("Try again") { _, _ -> resolveThenQueue(link) }
                        .setNegativeButton("Close", null)
                        .show()
                    return@runOnUiThread
                }
                FormatSheet.show(this, "What do you want from this link?", choices) { picked, subtitles ->
                    queueChoice(link, picked, subtitles)
                }
            }
        }.start()
    }

    private fun queueDirect(link: String) {
        Engine.enqueueAuto(listOf(link), this)
        afterQueueing()
    }

    private fun queueChoice(link: String, choice: Engine.Choice, subtitles: Boolean = false) {
        // The switch in the format sheet is the whole decision. Nothing is asked twice,
        // and nothing turns subtitles on because a setting somewhere else was left on.
        val subtitleMode = if (subtitles && choice.mode == Engine.Mode.VIDEO) "english" else "off"
        val added = Engine.enqueueChoice(link, choice.mode, choice.formatSelector, subtitleMode)
        afterQueueing()
        if (added == 0) toast("That link is already waiting in the queue. Its settings were updated.")
    }

    /** Stop exactly the row he pressed, and say so on the row. */
    private fun stopItem(item: Engine.Item) {
        if (Engine.stop(item.id)) {
            refresh()
        } else {
            toast("That one is not running any more.")
        }
    }

    private fun afterQueueing() {
        linksInput.setText("")
        pendingClipboard = null
        clipboardRow.visibility = View.GONE
        ensureNotificationPermission()
        DownloadService.start(this)
        refresh()
    }

    /** The row's own next step: sign in, update the engine, or simply try again. */
    private fun fixItem(item: Engine.Item) {
        when (item.fix) {
            Sites.Fix.SIGN_IN -> {
                val entry = Sites.forUrl(item.url)
                val hosts = entry?.hosts ?: listOf(Links.host(item.url)).filter { it.isNotEmpty() }
                val intent = Intent(this, LoginActivity::class.java)
                    .putExtra(LoginActivity.EXTRA_SITE, entry?.name ?: SiteProfiles.nameFor(item.url))
                    .putExtra(LoginActivity.EXTRA_URL, "https://${hosts.firstOrNull() ?: "example.com"}/")
                    .putStringArrayListExtra(LoginActivity.EXTRA_HOSTS, ArrayList(hosts))
                siteLogin.launch(intent)
            }
            Sites.Fix.UPDATE_ENGINE -> {
                EngineUpdater.run(this, prefs)
                toast("Updating the download engine. The row will say which version it moved to.")
            }
            Sites.Fix.RETRY -> {
                item.status = Engine.Status.QUEUED
                item.fix = Sites.Fix.NONE
                item.progress = 0
                item.detail = "Queued again"
                if (YankApp.ready) DownloadService.start(this)
                refresh()
            }
            Sites.Fix.NONE -> showItemDetails(item)
        }
    }

    private fun retryFailed() {
        Engine.retryFailed()
        if (YankApp.ready) DownloadService.start(this)
        refresh()
    }

    private fun addClipboardLink() {
        val link = pendingClipboard ?: return
        prefs.clipboardOffer = link
        val current = linksInput.text.toString().trim()
        linksInput.setText(if (current.isEmpty()) link else "$current\n$link")
        linksInput.setSelection(linksInput.text.length)
        pendingClipboard = null
        clipboardRow.visibility = View.GONE
    }

    private fun importCookies(uri: Uri) {
        Thread {
            val message = try {
                val target = java.io.File(filesDir, "cookies.txt")
                contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("empty file")
                val lines = target.readLines().count { it.isNotBlank() && !it.startsWith("#") }
                prefs.cookiesPath = target.absolutePath
                prefs.cookiesLabel = "Added ${lines} cookies"
                "Cookies loaded ($lines lines)."
            } catch (t: Throwable) {
                "Could not read that file: ${t.message ?: "unknown error"}"
            }
            runOnUiThread { toast(message) }
        }.start()
    }

    /** The sites that need a signed-in session, in the order the tests found them. */
    /** A failed download explains itself and lets the whole yt-dlp log be copied. */
    private fun showItemDetails(item: Engine.Item) {
        val body = buildString {
            append(item.detail)
            // The log usually starts with the same sentence the row already shows.
            if (item.log.isNotBlank() && !item.log.trim().startsWith(item.detail.trim())) {
                append("\n\n")
                append(item.log.takeLast(4000))
            } else if (item.log.isNotBlank() && item.log.trim().length > item.detail.trim().length) {
                append("\n\n")
                append(item.log.trim().removePrefix(item.detail.trim()).trim().takeLast(4000))
            }
        }
        val retryable = item.status == Engine.Status.FAILED
        val dialog = AlertDialog.Builder(this)
            .setTitle(item.title.ifBlank { "Download" })
            .setMessage(body)
            .setPositiveButton(if (retryable) "Retry" else "Close", null)
            .setNeutralButton("Copy log", null)
            .setNegativeButton(if (retryable) "Capture" else null, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Yank log", body))
                toast("Log copied.")
            }
            if (retryable) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    dialog.dismiss()
                    if (Engine.retry(item.id)) {
                        DownloadService.start(this)
                        refresh()
                    } else {
                        toast("That one is not failed any more.")
                    }
                }
                // The last route, offered only where everything else already failed, and
                // never started without him saying yes to the time it will take.
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                    dialog.dismiss()
                    startActivity(CaptureActivity.intent(this, item.url, item.mode == Engine.Mode.VIDEO))
                }
            }
        }
        dialog.show()
    }

    private fun chooseSiteToSignIn() {
        val options = Sites.entries.filter { it.hosts.isNotEmpty() }
        val labels = options.map { entry ->
            val state = when (entry.state) {
                Sites.State.WORKS -> "works without a login"
                Sites.State.NEEDS_LOGIN -> "needs a login"
                Sites.State.UNVERIFIED -> "not confirmed"
            }
            "${entry.name} - $state"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Sign in to a site")
            .setItems(labels) { _, index ->
                val entry = options[index]
                val intent = Intent(this, LoginActivity::class.java)
                    .putExtra(LoginActivity.EXTRA_SITE, entry.name)
                    .putExtra(LoginActivity.EXTRA_URL, "https://${entry.hosts.first()}/")
                    .putStringArrayListExtra(LoginActivity.EXTRA_HOSTS, ArrayList(entry.hosts))
                siteLogin.launch(intent)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSites() {
        val body = Sites.entries.joinToString("\n\n") { entry ->
            val state = when (entry.state) {
                Sites.State.WORKS -> "works"
                Sites.State.NEEDS_LOGIN -> "needs a login"
                Sites.State.UNVERIFIED -> "not confirmed"
            }
            "${entry.name} · $state\n${entry.note}"
        }
        AlertDialog.Builder(this)
            .setTitle("What Yank reads today")
            .setMessage(body)
            .setPositiveButton("Close", null)
            .show()
    }

    /**
     * What this build is, and what it is built on. The licences are not decoration:
     * Yank ships aria2 and NewPipe Extractor binaries, and both are copyleft.
     */
    private fun showAbout() {
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrDefault("unknown")
        val body = buildString {
            appendLine("Yank $version")
            appendLine()
            appendLine("NewPipe Extractor v0.27.1 - GPL-3.0")
            appendLine("Where YouTube and SoundCloud extraction comes from.")
            appendLine("github.com/TeamNewPipe/NewPipeExtractor")
            appendLine()
            appendLine("aria2 1.35.0 - GPL-2.0")
            appendLine("The downloader that does the transfer.")
            appendLine("github.com/aria2/aria2")
            appendLine()
            appendLine("aria2lib - Apache-2.0")
            appendLine("Packages aria2 for Android.")
            appendLine("github.com/devgianlu/aria2lib")
            appendLine()
            appendLine("AndroidX - Apache-2.0")
            appendLine()
            append("Yank itself is GPL-3.0. Its source is at github.com/linuxkiller9000/yank-app")
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("About Yank")
            .setMessage(body)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Yank about", dialog.findViewById<android.widget.TextView>(android.R.id.message)?.text ?: body))
                toast("Copied.")
            }
        }
        dialog.show()
        // The audio splitter is the one piece that cannot be tested off the phone, so the
        // app tests it on the phone with the clip it ships, and says what happened.
        Thread {
            val line = splitterCheck()
            runOnUiThread {
                if (!isFinishing) dialog.setMessage(body + "\n\n" + line)
            }
        }.apply { name = "yank-splitter-check"; start() }
    }

    /** Runs the demux on the bundled clip and reports the length of what came out. */
    private fun splitterCheck(): String = runCatching {
        val clip = java.io.File(cacheDir, "demux-clip.mp4")
        assets.open("demux-clip.mp4").use { input -> clip.outputStream().use { input.copyTo(it) } }
        val out = java.io.File(cacheDir, "demux-clip.m4a")
        out.delete()
        val ext = Media.stripAudio(clip, out)
            ?: return@runCatching "Audio splitter: found no audio track in the test clip."
        val seconds = Media.durationSeconds(out)
        "Audio splitter: ${"%.1f".format(seconds)} s of sound out of a 2.0 s test clip ($ext, ${out.length()} bytes)."
    }.getOrElse { t -> "Audio splitter: failed (${t.message ?: "no reason given"})." }

    /**
     * One choice, both kinds: a song goes to Music and a video to Movies unless he
     * wants everything in one folder. The row he picks on the sheet decides which of
     * the two it is, so there is no per-mode setting left to get out of step.
     */
    /** A cookie string he copied out of a browser, kept per site and never required. */
    private fun askForCookie(onSaved: () -> Unit) {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val site = android.widget.EditText(this).apply {
            hint = "instagram.com"
            setSingleLine(true)
        }
        val value = android.widget.EditText(this).apply {
            hint = "sessionid=...; csrftoken=..."
            setSingleLine(false)
            minLines = 3
        }
        column.addView(site)
        column.addView(value)
        AlertDialog.Builder(this)
            .setTitle("Paste cookies")
            .setView(column)
            .setPositiveButton("Save") { _, _ ->
                val host = site.text.toString().trim()
                val cookie = value.text.toString().trim()
                if (host.isBlank() || cookie.isBlank()) {
                    toast("A site and a cookie are both needed.")
                    return@setPositiveButton
                }
                CookieStore.put(this, host, cookie)
                toast("Cookies saved for $host.")
                onSaved()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseFolder() {
        val options = arrayOf("Music for songs, Movies for videos", "Everything in Download/Yank")
        val together = prefs.audioFolder == "Download/Yank" && prefs.videoFolder == "Download/Yank"
        AlertDialog.Builder(this)
            .setTitle("Where should Yank save?")
            .setSingleChoiceItems(options, if (together) 1 else 0) { dialog, which ->
                if (which == 0) {
                    prefs.audioFolder = "Music/Yank"
                    prefs.videoFolder = "Movies/Yank"
                } else {
                    prefs.audioFolder = "Download/Yank"
                    prefs.videoFolder = "Download/Yank"
                }
                renderFolders()
                dialog.dismiss()
            }
            .show()
    }

    private fun showSettings() {
        buildSettingsDialog().show()
    }

    private fun buildSettingsDialog(): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_settings)
        dialog.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }

        val formats = listOf("m4a")
        val qualities = listOf("best", "320", "256", "192", "128")
        val resolutions = listOf("best", "2160", "1440", "1080", "720", "480", "360")

        val formatSpinner = dialog.findViewById<Spinner>(R.id.format_spinner)
        val qualitySpinner = dialog.findViewById<Spinner>(R.id.quality_spinner)
        val resolutionSpinner = dialog.findViewById<Spinner>(R.id.resolution_spinner)
        val folderLabel = dialog.findViewById<TextView>(R.id.settings_folder_path)
        val engineStatus = dialog.findViewById<TextView>(R.id.update_engine_status)

        formatSpinner.adapter = labelAdapter(formats.map { it.uppercase() })
        qualitySpinner.adapter = labelAdapter(qualities.map { if (it == "best") "Best available" else "$it kbps" })
        resolutionSpinner.adapter = labelAdapter(resolutions.map { if (it == "best") "Best available" else "$it p" })
        formatSpinner.setSelection(formats.indexOf(prefs.audioFormat).coerceAtLeast(0))
        qualitySpinner.setSelection(qualities.indexOf(prefs.audioQuality).coerceAtLeast(0))
        resolutionSpinner.setSelection(resolutions.indexOf(prefs.videoQuality).coerceAtLeast(0))
        folderLabel.text = prefs.audioFolder + " · " + prefs.videoFolder

        dialog.findViewById<View>(R.id.settings_folder_row).setOnClickListener {
            dialog.dismiss()
            chooseFolder()
        }

        fun renderEngineStatus() {
            val state = EngineUpdater.state
            val current = state.to.ifBlank { EngineUpdater.version(this) }
            engineStatus.text = when {
                state.phase == EngineUpdater.Phase.CHECKING -> "Starting the engine…"
                state.phase == EngineUpdater.Phase.UPDATING -> "Updating yt-dlp…"
                state.text.isNotBlank() && state.phase != EngineUpdater.Phase.IDLE -> state.text
                // Nothing has asked the engine yet: say what it is, not a guess.
                else -> YtDlp.describe() + if (YtDlp.stale) {
                    ". Update available: about 3.1 MB. Tap to update, best on wifi."
                } else {
                    ". Tap to update yt-dlp."
                }
            }
        }
        renderEngineStatus()
        dialog.findViewById<View>(R.id.update_engine_row).setOnClickListener {
            engineStatus.text = "Updating yt-dlp…"
            EngineUpdater.update(this, prefs)
            EngineUpdater.listeners.add(object : () -> Unit {
                override fun invoke() {
                    runOnUiThread { if (!isFinishing) renderEngineStatus() }
                }
            })
        }

        val concurrencyState = dialog.findViewById<TextView>(R.id.concurrency_state)
        fun renderConcurrency() {
            concurrencyState.text = when (prefs.concurrency) {
                1 -> "One at a time. Gentlest on a slow connection."
                2 -> "Two at a time."
                else -> "Three at a time. Fastest, uses the most data at once."
            }
        }
        renderConcurrency()
        dialog.findViewById<View>(R.id.concurrency_row).setOnClickListener {
            prefs.concurrency = if (prefs.concurrency >= 3) 1 else prefs.concurrency + 1
            renderConcurrency()
        }

        val subtitlesState = dialog.findViewById<TextView>(R.id.subtitles_state)
        fun renderSubtitles() {
            subtitlesState.text = when (prefs.subtitles) {
                "english" -> "On. English subtitles are embedded in the video file."
                "all" -> "On. Every subtitle track the site offers is embedded."
                else -> "Off. Tap to turn on English, then all languages."
            }
        }
        renderSubtitles()
        dialog.findViewById<View>(R.id.subtitles_row).setOnClickListener {
            prefs.subtitles = when (prefs.subtitles) {
                "off" -> "english"
                "english" -> "all"
                else -> "off"
            }
            renderSubtitles()
        }

        val snapshotsState = dialog.findViewById<TextView>(R.id.snapshots_state)
        val snapshotBuild = UpdateChecker.isSnapshotBuild(this)
        fun renderSnapshots() {
            // The channel follows the build, not a switch: an install either is a
            // snapshot or it is not, and that is what its updater looks at.
            snapshotsState.text = if (snapshotBuild) {
                "This is a snapshot build. Its updater follows snapshots."
            } else {
                "This is a release build. Its updater follows releases only."
            }
        }
        renderSnapshots()
        dialog.findViewById<View>(R.id.snapshots_row).setOnClickListener {
            toast(
                if (snapshotBuild) {
                    "This is a snapshot build, so it follows snapshots."
                } else {
                    "This is a release build. Install a snapshot to follow snapshots."
                }
            )
        }

        val cookiesState = dialog.findViewById<TextView>(R.id.cookies_state)
        fun renderCookies() {
            val stored = CookieStore.all(this)
            cookiesState.text = when {
                stored.isNotEmpty() -> stored.size.toString() + " site" + (if (stored.size == 1) "" else "s") +
                    " with cookies he added: " + stored.keys.joinToString(", ")
                prefs.cookiesPath.isNotBlank() -> prefs.cookiesLabel.ifBlank { "Cookies loaded." }
                else -> "Optional. Only private posts need one."
            }
        }
        renderCookies()
        dialog.findViewById<TextView>(R.id.login_state).text =
            if (prefs.cookiesPath.isNotBlank()) {
                "Cookies in place. Add another site any time."
            } else {
                "Instagram, Vimeo and Reddit need a signed-in session."
            }
        dialog.findViewById<View>(R.id.login_row).setOnClickListener {
            dialog.dismiss()
            chooseSiteToSignIn()
        }
        dialog.findViewById<View>(R.id.cookies_row).setOnClickListener {
            val stored = CookieStore.all(this)
            val options = mutableListOf("Paste a cookie for a site", "Import a cookies.txt file")
            if (stored.isNotEmpty()) options.add("Remove the cookies he added")
            AlertDialog.Builder(this)
                .setTitle("Cookies")
                .setItems(options.toTypedArray()) { _, which ->
                    when (which) {
                        0 -> askForCookie { renderCookies() }
                        1 -> pickCookies.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
                        else -> {
                            CookieStore.clear(this)
                            renderCookies()
                            toast("Stored cookies removed.")
                        }
                    }
                }
                .show()
        }
        dialog.findViewById<View>(R.id.sites_row).setOnClickListener { showSites() }
        dialog.findViewById<View>(R.id.about_row).setOnClickListener {
            dialog.dismiss()
            showAbout()
        }

        dialog.findViewById<View>(R.id.check_updates_row).setOnClickListener {
            val status = dialog.findViewById<TextView>(R.id.update_check_status)
            status.text = "Checking…"
            Thread {
                val diagnosis = UpdateChecker.diagnose(this, prefs)
                runOnUiThread {
                    // The row shows what was asked and what came back, so a screenshot
                    // of it answers "why did it say there is nothing" without a log.
                    status.text = diagnosis.detail
                    if (diagnosis.release != null) {
                        pendingUpdate = diagnosis.release
                        dialog.dismiss()
                        checkForUpdates(true)
                    }
                }
            }.start()
        }

        dialog.findViewById<View>(R.id.settings_cancel).setOnClickListener { dialog.dismiss() }
        dialog.findViewById<View>(R.id.settings_save).setOnClickListener {
            prefs.audioFormat = formats[formatSpinner.selectedItemPosition]
            prefs.audioQuality = qualities[qualitySpinner.selectedItemPosition]
            prefs.videoQuality = resolutions[resolutionSpinner.selectedItemPosition]
            dialog.dismiss()
            renderFolders()
            refresh()
        }
        return dialog
    }

    private fun labelAdapter(values: List<String>): ArrayAdapter<String> =
        object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, values) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent) as TextView
                view.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                view.textSize = 14f
                view.setPadding(8, 26, 8, 26)
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent) as TextView
                view.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                view.textSize = 14f
                view.setPadding(24, 30, 24, 30)
                return view
            }
        }

    private fun checkForUpdates(announce: Boolean) {
        if (UpdateBus.state == UpdateBus.State.DOWNLOADING || UpdateBus.state == UpdateBus.State.VERIFYING) {
            if (announce) toast("An update is already downloading.")
            return
        }
        UpdateBus.publish(UpdateBus.State.CHECKING, "Checking for updates…", 0, 0, 0)
        Thread {
            val (release, message) = UpdateChecker.check(this, prefs)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (release != null) {
                    pendingUpdate = release
                    UpdateBus.release = release
                    UpdateBus.publish(UpdateBus.State.FOUND, message, 0, 0, release.sizeBytes)
                } else {
                    UpdateBus.publish(UpdateBus.State.IDLE, message, 0, 0, 0)
                }
                if (announce) toast(message)
            }
        }.start()
    }

    /** Every update state draws something. Nothing about this is silent. */
    private fun renderUpdate() {
        val row = findViewById<View>(R.id.update_row) ?: return
        val title = findViewById<TextView>(R.id.update_title)
        val note = findViewById<TextView>(R.id.update_note)
        val bar = findViewById<ProgressBar>(R.id.update_progress)
        val install = findViewById<TextView>(R.id.update_install)
        val skip = findViewById<TextView>(R.id.update_skip)
        val release = UpdateBus.release

        when (UpdateBus.state) {
            UpdateBus.State.IDLE -> {
                row.visibility = View.GONE
                bar.visibility = View.GONE
            }
            UpdateBus.State.CHECKING -> {
                row.visibility = View.VISIBLE
                title.text = "Checking for updates"
                note.text = "Asking the release feed…"
                bar.visibility = View.GONE
                install.visibility = View.GONE
                skip.visibility = View.GONE
            }
            UpdateBus.State.FOUND -> {
                row.visibility = View.VISIBLE
                title.text = "Yank ${release?.version} is available"
                note.text = buildString {
                    if (release != null && release.sizeBytes > 0) {
                        append(Media.humanSize(release.sizeBytes))
                        append(" · ")
                    }
                    append("You are on ${UpdateChecker.currentVersion(this@MainActivity)}")
                    append("\nEngine: ${YtDlp.describe()}")
                }
                bar.visibility = View.GONE
                install.visibility = View.VISIBLE
                install.text = "Install"
                skip.visibility = View.VISIBLE
            }
            UpdateBus.State.DOWNLOADING -> {
                row.visibility = View.VISIBLE
                title.text = "Downloading Yank ${release?.version}"
                note.text = if (UpdateBus.total > 0) {
                    "${Media.humanSize(UpdateBus.bytes)} of ${Media.humanSize(UpdateBus.total)} · ${UpdateBus.progress}%"
                } else {
                    "${Media.humanSize(UpdateBus.bytes)} so far"
                }
                bar.visibility = View.VISIBLE
                bar.progress = UpdateBus.progress
                install.visibility = View.GONE
                skip.visibility = View.GONE
            }
            UpdateBus.State.VERIFYING -> {
                row.visibility = View.VISIBLE
                title.text = "Checking the download"
                note.text = "Making sure it is Yank and signed with the same key…"
                bar.visibility = View.VISIBLE
                bar.progress = 100
                install.visibility = View.GONE
                skip.visibility = View.GONE
            }
            UpdateBus.State.READY -> {
                row.visibility = View.VISIBLE
                // Remember it: a restart must not lose a finished download.
                UpdateBus.file?.let { file ->
                    if (file.isFile) {
                        prefs.readyUpdatePath = file.absolutePath
                        prefs.readyUpdateVersion = release?.version ?: ""
                    }
                }
                title.text = "Yank ${release?.version} is ready to install"
                note.text = "${Media.humanSize(UpdateBus.bytes)} · Android asks you to confirm once"
                bar.visibility = View.VISIBLE
                bar.progress = 100
                install.visibility = View.VISIBLE
                install.text = "Install"
                skip.visibility = View.GONE
            }
            UpdateBus.State.INSTALLING -> {
                row.visibility = View.VISIBLE
                title.text = "Waiting for Android's installer"
                note.text = "Confirm there. If it closed without installing, tap Install again."
                bar.visibility = View.VISIBLE
                bar.progress = 100
                install.visibility = View.VISIBLE
                install.text = "Install"
                skip.visibility = View.GONE
            }
            UpdateBus.State.FAILED -> {
                row.visibility = View.VISIBLE
                title.text = "The update did not go through"
                note.text = UpdateBus.message
                bar.visibility = View.GONE
                install.visibility = View.VISIBLE
                install.text = "Retry"
                skip.visibility = View.GONE
            }
        }
    }

    private fun skipUpdate() {
        val release = UpdateBus.release ?: pendingUpdate ?: return
        prefs.skippedVersion = release.version
        pendingUpdate = null
        UpdateBus.reset()
        toast("Yank ${release.version} will not be offered again.")
    }

    private fun installUpdate() {
        when (UpdateBus.state) {
            UpdateBus.State.READY, UpdateBus.State.INSTALLING -> {
                val file = UpdateBus.file
                if (file == null || !file.isFile) {
                    UpdateBus.publish(UpdateBus.State.FAILED, "The downloaded file is gone. Tap retry.")
                    return
                }
                when (val result = UpdateChecker.install(this, file)) {
                    is UpdateChecker.InstallResult.Opened -> {
                        UpdateBus.publish(
                            UpdateBus.State.INSTALLING,
                            "Android's installer is open. Confirm the install there; if nothing happened, tap Install again.",
                            100,
                            file.length(),
                            file.length()
                        )
                    }
                    is UpdateChecker.InstallResult.NeedsPermission -> {
                        // Come back and finish the job without asking again.
                        resumeInstallAfterPermission = true
                        UpdateBus.publish(
                            UpdateBus.State.READY,
                            "Allow Yank to install apps on the next screen, then come back: the install continues on its own.",
                            100,
                            file.length(),
                            file.length()
                        )
                    }
                    is UpdateChecker.InstallResult.Failed -> {
                        UpdateBus.publish(UpdateBus.State.FAILED, result.reason, 0, 0, 0)
                    }
                }
            }
            UpdateBus.State.FAILED, UpdateBus.State.FOUND -> {
                val release = UpdateBus.release ?: pendingUpdate
                if (release == null) {
                    checkForUpdates(true)
                    return
                }
                pendingUpdate = release
                UpdateService.start(this, release)
            }
            else -> Unit
        }
    }

    /** A finished download survives a restart: the file is on disk, so offer it again. */
    private fun restoreReadyUpdate() {
        val path = prefs.readyUpdatePath
        if (path.isBlank()) return
        val file = java.io.File(path)
        if (!file.isFile || file.length() == 0L) {
            prefs.readyUpdatePath = ""
            prefs.readyUpdateVersion = ""
            return
        }
        UpdateBus.release = UpdateChecker.Release(
            version = prefs.readyUpdateVersion,
            apkUrl = "",
            notes = "",
            prerelease = false,
            sizeBytes = file.length()
        )
        UpdateBus.file = file
        UpdateBus.publish(UpdateBus.State.READY, "Ready to install.", 100, file.length(), file.length())
    }

    /**
     * The whole story of one saved file, on the clipboard. A row that saved fine can
     * still be wrong, and without this the only thing he can send is "it is broken".
     */
    private fun copyHistory(entry: HistoryEntry) {
        val body = buildString {
            append(entry.title).append('\n')
            append("saved ").append(entry.whenText).append(" · ").append(entry.sizeText)
            append('\n').append(entry.mime)
            if (entry.detail.isNotBlank()) append('\n').append(entry.detail)
            else append("\n(saved before this build, so it has no engine line)")
            if (entry.log.isNotBlank()) append('\n').append(entry.log)
            append('\n').append(entry.uri)
        }
        // The log is the evidence, and removing a row is the only way history loses one,
        // so both live behind the same button rather than a long press nobody finds.
        val dialog = AlertDialog.Builder(this)
            .setTitle(entry.title.ifBlank { "Saved file" })
            .setMessage(body)
            .setPositiveButton("Copy log", null)
            .setNeutralButton("Remove from history", null)
            .setNegativeButton("Close", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Yank log", body))
                toast("Log copied.")
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                prefs.removeHistory(entry)
                dialog.dismiss()
                refresh()
                toast("Removed from history. The file itself is untouched.")
            }
        }
        dialog.show()
    }

    private fun openEntry(entry: HistoryEntry) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(entry.uri), entry.mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("No app on this phone can open that file type.")
        }
    }

    private fun toggleTheme() {
        prefs.darkTheme = !prefs.darkTheme
        AppCompatDelegate.setDefaultNightMode(
            if (prefs.darkTheme) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
        recreate()
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 91)
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val links = Links.extract(shared)
        if (links.isEmpty()) return
        val current = linksInput.text.toString().trim()
        linksInput.setText(if (current.isEmpty()) links.joinToString("\n") else "$current\n${links.joinToString("\n")}")
        showPage(0)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        EngineBus.listeners.add(refreshListener)
        refresh()
        if (resumeInstallAfterPermission) {
            resumeInstallAfterPermission = false
            if (UpdateBus.state == UpdateBus.State.READY) installUpdate()
        }
        // An update that already went in leaves nothing to offer, and neither does a
        // file that Android will not install over what is already here. Both are
        // judged on the version code, not on two differently-shaped version names.
        val saved = prefs.readyUpdateVersion
        if (saved.isNotBlank()) {
            val installed = UpdateChecker.currentVersion(this)
            val path = prefs.readyUpdatePath
            val blocker = if (path.isNotBlank()) {
                val file = java.io.File(path)
                if (file.isFile) UpdateChecker.versionBlocker(this, file) else "the file is gone"
            } else {
                "the file is gone"
            }
            if (UpdateChecker.compare(installed, saved) >= 0) {
                prefs.readyUpdatePath = ""
                prefs.readyUpdateVersion = ""
                UpdateBus.reset()
            } else if (blocker != null && UpdateBus.state == UpdateBus.State.READY) {
                val kept = UpdateBus.file?.let { UpdateChecker.saveToDownloads(this, it) }
                UpdateBus.publish(
                    UpdateBus.State.FAILED,
                    if (kept != null) {
                        "Android would not take the update: $blocker Saved to $kept - open it from Files to install by hand."
                    } else {
                        "Android would not take the update: $blocker"
                    },
                    0, 0, 0
                )
            }
        }
    }

    override fun onPause() {
        EngineBus.listeners.remove(refreshListener)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) checkClipboard()
    }

    /**
     * Android only lets the app that has focus read the clipboard, so this runs
     * every time Yank comes back to the front rather than in the background.
     */
    private fun checkClipboard() {
        val manager = getSystemService(ClipboardManager::class.java) ?: return
        if (!manager.hasPrimaryClip()) return
        val text = manager.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        val link = Links.extract(text).firstOrNull()
        if (link == null) {
            // The clipboard holds something that is not a link: stop offering the old one.
            if (pendingClipboard != null) {
                pendingClipboard = null
                clipboardRow.visibility = View.GONE
            }
            return
        }
        val known = Engine.snapshot().any { it.url == link } || linksInput.text.toString().contains(link)
        if (known) {
            clipboardRow.visibility = View.GONE
            return
        }
        // Offered once already: an unchanged clipboard must not keep asking.
        if (link == prefs.clipboardOffer && pendingClipboard != link) {
            clipboardRow.visibility = View.GONE
            return
        }
        prefs.clipboardOffer = link
        pendingClipboard = link
        clipboardText.text = link
        clipboardRow.visibility = View.VISIBLE
    }

    private fun startEngine() {
        engineText.text = "Starting the download engine…"
        engineAction.visibility = View.GONE
        engineProgress.visibility = View.VISIBLE
        Thread {
            try {
                Runner.init(this)
                YankApp.engineVersion = Runner.version()
                YankApp.initError = null
                YankApp.ready = true
            } catch (t: Throwable) {
                YankApp.ready = false
                YankApp.initError = Runner.lastError() ?: (t.message ?: "unknown error")
            }
            runOnUiThread { if (!isFinishing) renderEngine() }
        }.start()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
