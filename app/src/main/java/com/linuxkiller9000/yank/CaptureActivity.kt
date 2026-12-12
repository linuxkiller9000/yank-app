package com.linuxkiller9000.yank

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * The last route: play the link in a WebView and record what actually plays.
 *
 * Everything else has already failed by the time this opens, so it is never offered as a
 * shortcut and never starts on its own. It records in real time, which is the honest cost:
 * a two hour video takes two hours, the screen stays on, and the phone gets warm. What
 * comes out is a capture, not the original file, and the row says so.
 *
 * The recorder is asked for MP4 with H.264 and AAC first, so what lands is a normal file
 * the gallery shows. If this phone's WebView refuses MP4, it records WebM instead rather
 * than failing, and says which one it got. If it cannot capture at all, it says that and
 * stops: it never pretends to record.
 */
class CaptureActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var status: TextView
    private lateinit var elapsed: TextView
    private lateinit var stopButton: Button

    private val writer = Executors.newSingleThreadExecutor()
    private var output: FileOutputStream? = null
    private var outFile: File? = null
    private var container = "mp4"
    private var videoJob = true
    private var finished = false
    private var started = false

    private val link: String get() = intent.getStringExtra(EXTRA_URL).orEmpty()
    private val video: Boolean get() = intent.getBooleanExtra(EXTRA_VIDEO, true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        videoJob = video
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#101114"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        status = TextView(this).apply {
            text = "Opening the page…"
            setTextColor(Color.parseColor("#E8EAED"))
            textSize = 13f
        }
        elapsed = TextView(this).apply {
            text = "0:00"
            setTextColor(Color.parseColor("#9AA0A6"))
            textSize = 12f
            setPadding(0, dp(4), 0, dp(8))
        }
        stopButton = Button(this).apply {
            text = "Stop and keep what is recorded"
            isEnabled = false
            setOnClickListener { stopCapture() }
        }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = Net.DESKTOP_UA
            addJavascriptInterface(Bridge(), "YankCapture")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    arm()
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(status)
        root.addView(elapsed)
        root.addView(webView)
        root.addView(stopButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        setContentView(root)

        // His words, and a real choice: nothing records until he says so.
        AlertDialog.Builder(this)
            .setTitle("Every other way failed")
            .setMessage(
                "All the ways have been broken this time. Would you like to take as much time " +
                    "as your media duration is?\n\nThis plays the page and records it as it plays, " +
                    "so a two hour video takes two hours. Keep the screen on and leave Yank in front. " +
                    "You can stop at any point and keep what was recorded."
            )
            .setPositiveButton("Record it") { _, _ -> begin() }
            .setNegativeButton("No, close this") { _, _ ->
                finish()
            }
            .setCancelable(false)
            .show()
    }

    private fun begin() {
        started = true
        webView.loadUrl(link)
    }

    private fun arm() {
        if (!started || finished) return
        webView.evaluateJavascript(CAPTURE_JS, null)
    }

    private fun stopCapture() {
        stopButton.isEnabled = false
        status.text = "Finishing the file…"
        webView.evaluateJavascript(
            "(function(){ try { if (window.__yankRec && window.__yankRec.state !== 'inactive') { window.__yankRec.stop(); return 'stopped'; } } catch(e) {} return 'idle'; })()",
            null
        )
        webView.postDelayed({ finalizeAndPublish() }, 1500)
    }

    private fun finalizeAndPublish() {
        if (finished) return
        finished = true
        runCatching { output?.flush(); output?.close() }
        output = null
        val file = outFile
        if (file == null || !file.isFile || file.length() <= 0) {
            status.text = "Nothing was captured, so nothing was saved."
            webView.postDelayed({ finish() }, 1200)
            return
        }
        if (container != "webm") {
            publish(file)
            return
        }
        // This phone would only record WebM, and an MP4 is what he asked for, so the
        // conversion happens now, before anything is published. If it fails, he gets the
        // reason rather than a file his gallery will not open.
        stopButton.isEnabled = false
        status.text = "Converting to MP4…"
        Thread {
            val converted = runCatching {
                if (videoJob) Transcode.webmToMp4(file, cacheDir) { percent, message ->
                    runOnUiThread { status.text = "$message $percent%" }
                } else {
                    Transcode.webmToM4a(file, cacheDir) { percent, message ->
                        runOnUiThread { status.text = "$message $percent%" }
                    }
                }
            }
            runOnUiThread {
                converted.onSuccess { publish(it, convertedFrom = "webm") }
                converted.onFailure { failure ->
                    status.text = "Recorded it, but it could not be converted to MP4: " +
                        (failure.message ?: "no reason given")
                    stopButton.text = "Close"
                    stopButton.isEnabled = true
                    stopButton.setOnClickListener { finish() }
                }
            }
        }.start()
    }

    private fun publish(file: File, convertedFrom: String? = null) {
        val prefs = Prefs(this)
        val folder = prefs.folderFor(if (videoJob) Engine.Mode.VIDEO else Engine.Mode.AUDIO)
        val uri = Media.publish(this, file, videoJob, folder)
        if (uri == null) {
            status.text = "Captured ${Media.humanSize(file.length())}, but it could not be added to your library."
        } else {
            val what = file.name.substringAfterLast('.', "mp4").uppercase()
            val note = if (convertedFrom != null) {
                "recorded as ${convertedFrom.uppercase()}, converted to $what"
            } else {
                "recorded as $what"
            }
            status.text = "Saved the capture as $what. It is a recording of the page playing, not the original file."
            prefs.addHistory(
                HistoryEntry(
                    title = "Capture of ${Links.host(link).ifBlank { "a link" }}",
                    uri = uri.toString(),
                    mime = Media.mimeFor(file.name),
                    whenText = java.text.SimpleDateFormat("d MMM \u00b7 HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date()),
                    sizeText = Media.humanSize(file.length()),
                    video = videoJob,
                    detail = "$note, a capture not the original",
                    log = "capture of $link\n$note\n${Media.humanSize(file.length())}\n$uri"
                )
            )
        }
        stopButton.text = "Close"
        stopButton.isEnabled = true
        stopButton.setOnClickListener { finish() }
    }

    override fun onDestroy() {
        runCatching { output?.close() }
        writer.shutdown()
        runCatching { webView.destroy() }
        super.onDestroy()
    }

    /** The page talks to the app through here, one chunk at a time. */
    inner class Bridge {
        @JavascriptInterface
        fun ready(mime: String, durationSec: Double) {
            runOnUiThread {
                container = if (mime.contains("mp4")) "mp4" else "webm"
                status.text = "Recording as ${container.uppercase()}. This takes as long as the media runs."
                elapsed.text = "0:00 of ${clock(durationSec)}"
                stopButton.isEnabled = true
            }
        }

        @JavascriptInterface
        fun chunk(base64: String) {
            val bytes = runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull() ?: return
            writer.execute {
                runCatching {
                    val file = outFile ?: File(cacheDir, "capture.${if (videoJob) container else "m4a"}").also {
                        outFile = it
                        output = FileOutputStream(it)
                    }
                    output?.write(bytes)
                    output?.flush()
                }
            }
        }

        @JavascriptInterface
        fun progress(seconds: Double, total: Double) {
            runOnUiThread { elapsed.text = "${clock(seconds)} of ${clock(total)}" }
        }

        @JavascriptInterface
        fun failed(reason: String) {
            runOnUiThread {
                status.text = reason
                stopButton.isEnabled = false
                webView.postDelayed({ finish() }, 2500)
            }
        }

        @JavascriptInterface
        fun ended() {
            runOnUiThread { stopCapture() }
        }
    }

    private fun clock(seconds: Double): String {
        val total = seconds.toInt().coerceAtLeast(0)
        return "%d:%02d".format(total / 60, total % 60)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_VIDEO = "video"

        fun intent(context: Context, url: String, video: Boolean): Intent =
            Intent(context, CaptureActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_VIDEO, video)

        /**
         * The page side. It waits for a media element that has a duration, asks the
         * recorder for MP4 first, falls back to WebM, and reports exactly why if it can
         * do neither.
         */
        private val CAPTURE_JS = """
        (function () {
          if (window.__yankArming) return;
          window.__yankArming = true;
          var tries = 0;
          function pickMime(video) {
            var wanted = video
              ? ['video/mp4;codecs=avc1.42E01E,mp4a.40.2', 'video/mp4', 'video/webm;codecs=vp8,opus', 'video/webm']
              : ['audio/mp4;codecs=mp4a.40.2', 'audio/mp4', 'audio/webm;codecs=opus', 'audio/webm'];
            for (var i = 0; i < wanted.length; i++) {
              if (window.MediaRecorder && MediaRecorder.isTypeSupported(wanted[i])) return wanted[i];
            }
            return '';
          }
          function tick() {
            tries++;
            var el = document.querySelector('video') || document.querySelector('audio');
            if (window.YankCapture && window.YankCapture.unsupported && tries > 2) return;
            if (!el || !isFinite(el.duration) || el.duration <= 0) {
              if (tries < 120) return setTimeout(tick, 1000);
              window.YankCapture.failed('No playable media appeared on this page, so nothing could be recorded.');
              return;
            }
            if (!el.captureStream) {
              window.YankCapture.failed('This phone\'s browser cannot capture a playing video, so the last route is closed here.');
              return;
            }
            var mime = pickMime(el.tagName.toLowerCase() === 'video');
            if (!mime) {
              window.YankCapture.failed('This phone\'s browser has no recorder that can write a playable file.');
              return;
            }
            try { el.play(); } catch (e) {}
            var stream = el.captureStream();
            var rec = new MediaRecorder(stream, { mimeType: mime });
            window.__yankRec = rec;
            window.YankCapture.ready(mime, el.duration);
            rec.ondataavailable = function (e) {
              if (!e.data || !e.data.size) return;
              var reader = new FileReader();
              reader.onloadend = function () {
                var s = String(reader.result);
                window.YankCapture.chunk(s.substring(s.indexOf(',') + 1));
              };
              reader.readAsDataURL(e.data);
            };
            rec.onstop = function () { window.YankCapture.ended(); };
            var timer = setInterval(function () {
              window.YankCapture.progress(el.currentTime, el.duration);
              if (el.ended) { clearInterval(timer); if (rec.state !== 'inactive') rec.stop(); }
            }, 1000);
            rec.start(2000);
          }
          tick();
        })();
        """.trimIndent()
    }
}
