package com.linuxkiller9000.yank

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.ServerSocket

/**
 * aria2c as the transfer backend. The binary ships in the APK as a native library
 * (the one place Android lets an app execute a file it ships), starts once with
 * the app and stays up for the session, and jobs are handed to it over its own
 * JSON-RPC on localhost. It does the segmenting, the parallel connections, the
 * retries and the resume; we only pick the URL, the folder and the name, and read
 * back the numbers it reports.
 */
object Aria2 {

    @Volatile
    private var process: Process? = null

    @Volatile
    private var secret: String = ""

    @Volatile
    private var port: Int = 0

    @Volatile
    private var failure: String? = null

    private val lock = Any()

    fun binary(context: Context): File? =
        File(context.applicationInfo.nativeLibraryDir, "libaria2c.so").takeIf { it.isFile }

    /**
     * The system trust store as one PEM file. Android keeps the roots in the
     * AndroidCAStore keystore; aria2c ships with none of them, so without this every
     * HTTPS link fails its certificate check even though the phone trusts the site.
     * Written once and reused.
     */
    private fun caBundle(context: Context, work: File): File? {
        val pem = File(work, "cacert.pem")
        if (pem.isFile && pem.length() > 0L) return pem
        return runCatching {
            val store = java.security.KeyStore.getInstance("AndroidCAStore")
            store.load(null, null)
            val text = StringBuilder()
            for (alias in java.util.Collections.list(store.aliases())) {
                val certificate = store.getCertificate(alias) ?: continue
                val body = android.util.Base64.encodeToString(certificate.encoded, android.util.Base64.NO_WRAP)
                text.append("-----BEGIN CERTIFICATE-----\n")
                body.chunked(64).forEach { text.append(it).append('\n') }
                text.append("-----END CERTIFICATE-----\n")
            }
            if (text.isEmpty()) return null
            val temp = File(work, "cacert.pem.tmp")
            temp.writeText(text.toString())
            if (!temp.renameTo(pem)) return null
            pem.takeIf { it.length() > 0L }
        }.getOrNull()
    }

    fun isRunning(): Boolean = process?.isAlive == true

    fun lastError(): String? = failure

    fun start(context: Context): Boolean {
        if (isRunning()) return true
        synchronized(lock) {
            if (isRunning()) return true
            val binary = binary(context)
            if (binary == null) {
                failure = "aria2c is not in this build"
                return false
            }
            val work = File(context.filesDir, "aria2").apply { mkdirs() }
            secret = java.util.UUID.randomUUID().toString().replace("-", "")
            port = freePort()
            val command = mutableListOf(
                binary.absolutePath,
                "--enable-rpc",
                "--rpc-listen-all=false",
                "--rpc-listen-port=$port",
                "--rpc-secret=$secret",
                "--no-conf",
                "--dir=${work.absolutePath}",
                "--file-allocation=none",
                "--continue=true",
                "--auto-file-renaming=false",
                "--allow-overwrite=true",
                "--max-concurrent-downloads=3",
                "--summary-interval=0",
                "--console-log-level=warn"
            )
            // aria2c is built without a CA store, so every real HTTPS server looks like
            // an unknown issuer to it. Hand it the phone's own roots.
            caBundle(context, work)?.let { command.add("--ca-certificate=${it.absolutePath}") }
            try {
                val started = ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(File(work, "aria2.log")))
                    .start()
                process = started
                // Wait for the RPC port to answer before handing it any work. Every call
                // needs the token, including this one: without it aria2c answers with an
                // error and the engine looks dead when it is running fine.
                val deadline = System.currentTimeMillis() + 10_000
                var why = "no answer"
                while (System.currentTimeMillis() < deadline) {
                    if (!started.isAlive) break
                    val probe = runCatching { call("aria2.getVersion", JSONArray().put("token:$secret"), 2000) }
                    if (probe.isSuccess) {
                        failure = null
                        return true
                    }
                    why = probe.exceptionOrNull()?.let { t ->
                        (t.message ?: "").ifBlank { t.javaClass.simpleName }
                    } ?: "no answer"
                    Thread.sleep(150)
                }
                val alive = started.isAlive
                val exit = if (alive) "" else " (it exited with code ${runCatching { started.exitValue() }.getOrNull() ?: "unknown"})"
                val log = File(work, "aria2.log")
                val logTail = tail(log).ifBlank { if (log.length() == 0L) "the log is empty" else "the log has nothing readable" }
                failure = "aria2c on port $port: $why; ${if (alive) "the process was still running" else "the process was gone$exit"}; log: $logTail"
                runCatching { started.destroy() }
                process = null
                return false
            } catch (t: Throwable) {
                failure = t.message ?: t.javaClass.simpleName
                return false
            }
        }
    }

    fun stop() {
        runCatching { call("aria2.shutdown", JSONArray().put("token:$secret"), 2000) }
        runCatching { process?.destroy() }
        process = null
    }

    /** One file, downloaded by aria2, with its own progress and speed. */
    fun download(
        context: Context,
        url: String,
        headers: Map<String, String>,
        dest: File,
        onProgress: (Transfer.Progress) -> Unit,
        cancelled: () -> Boolean
    ): Long {
        if (!start(context)) throw IOException(failure ?: "aria2c would not start")
        dest.parentFile?.mkdirs()

        // A URL that carries its own range= parameter (googlevideo) refuses a
        // request whose Range header disagrees with it, so those get one connection.
        val pinned = url.contains("range=")
        val options = JSONObject()
            .put("dir", dest.parentFile?.absolutePath ?: ".")
            .put("out", dest.name)
            .put("split", if (pinned) "1" else "4")
            .put("max-connection-per-server", if (pinned) "1" else "4")
            .put("min-split-size", "1M")
            .put("continue", "true")
            .put("file-allocation", "none")
            .put("auto-file-renaming", "false")
            .put("allow-overwrite", "true")
        if (headers.isNotEmpty()) {
            val list = JSONArray()
            headers.forEach { (name, value) -> list.put("$name: $value") }
            options.put("header", list)
        }

        val gid = call(
            "aria2.addUri",
            JSONArray()
                .put("token:$secret")
                .put(JSONArray().put(url))
                .put(options),
            15000
        )?.toString() ?: throw IOException("aria2c accepted no job for this link")

        try {
            while (true) {
                if (cancelled()) {
                    runCatching { call("aria2.forceRemove", JSONArray().put("token:$secret").put(gid), 5000) }
                    throw Net.Cancelled()
                }
                val status = call(
                    "aria2.tellStatus",
                    JSONArray()
                        .put("token:$secret")
                        .put(gid)
                        .put(JSONArray().put("status").put("completedLength").put("totalLength").put("downloadSpeed")),
                    10000
                ) as? JSONObject ?: throw IOException("aria2c lost the job")

                val state = status.optString("status")
                val done = status.optString("completedLength").toLongOrNull() ?: 0L
                val total = status.optString("totalLength").toLongOrNull() ?: 0L
                val speed = status.optString("downloadSpeed").toLongOrNull() ?: 0L
                onProgress(Transfer.Progress(done, total, speed, 0, 4))

                when (state) {
                    "complete" -> break
                    "error" -> throw IOException(aria2Error(gid))
                    "removed" -> throw Net.Cancelled()
                }
                Thread.sleep(300)
            }
        } finally {
            runCatching { call("aria2.removeDownloadResult", JSONArray().put("token:$secret").put(gid), 3000) }
        }

        if (!dest.isFile) throw IOException("aria2c finished but wrote no file")
        return dest.length()
    }

    private fun aria2Error(gid: String): String {
        val detail = runCatching {
            call(
                "aria2.tellStatus",
                JSONArray().put("token:$secret").put(gid).put(JSONArray().put("errorCode").put("errorMessage")),
                5000
            ) as? JSONObject
        }.getOrNull()
        val message = detail?.optString("errorMessage").orEmpty()
        val code = detail?.optString("errorCode").orEmpty()
        return when {
            message.isNotBlank() -> message
            code.isNotBlank() -> "aria2c stopped with error $code"
            else -> "aria2c could not download this link"
        }
    }

    private fun call(method: String, params: JSONArray, timeoutMs: Int): Any? {
        val body = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", "yank")
            .put("method", method)
            .put("params", params)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val reply = Net.request(
            method = "POST",
            url = "http://127.0.0.1:$port/jsonrpc",
            headers = mapOf("Content-Type" to "application/json"),
            body = body,
            timeoutMs = timeoutMs
        )
        if (reply.code !in 200..299) throw IOException("aria2c answered HTTP ${reply.code}")
        val json = JSONObject(reply.body)
        if (json.has("error")) {
            val error = json.optJSONObject("error")
            throw IOException(error?.optString("message").orEmpty().ifBlank { "aria2c refused the job" })
        }
        return json.opt("result")
    }

    private fun freePort(): Int = runCatching {
        ServerSocket(0).use { it.localPort }
    }.getOrDefault(6800)

    private fun tail(file: File): String = runCatching {
        file.readLines().takeLast(3).joinToString(" ").take(180)
    }.getOrDefault("")
}
