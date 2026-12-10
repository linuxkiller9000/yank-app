package com.linuxkiller9000.yank

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipInputStream

/**
 * The media engine (CPython, ffmpeg and yt-dlp) lives in the app's own data
 * directory, fetched once, instead of inside the APK. The APK then stays small
 * enough that an update is a quick download, and yt-dlp can move on its own
 * without an app install at all.
 */
object EnginePack {

    const val VERSION = 1
    private const val BASE = "https://github.com/linuxkiller9000/yank-app/releases/download/engine-1"

    data class Asset(val abi: String, val name: String, val sha256: String, val bytes: Long)

    private val assets = listOf(
        Asset(
            "arm64-v8a",
            "engine-arm64-1.zip",
            "480ba2422f17f23d6a812e0aefdade8c25417f07ca83e161bb8d62a1a5034083",
            53_102_019L
        ),
        Asset(
            "armeabi-v7a",
            "engine-armv7-1.zip",
            "2c54bf2792bc6ad6747e32e6481ea77626554ff86bed8993322da0204ba7c482",
            46_470_627L
        )
    )

    enum class Phase { UNKNOWN, MISSING, DOWNLOADING, UNPACKING, READY, FAILED }

    data class State(val phase: Phase, val text: String = "", val progress: Int = 0, val bytes: Long = 0, val total: Long = 0)

    val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var state = State(Phase.UNKNOWN)

    @Volatile
    private var busy = false

    fun root(context: Context): File =
        File(context.noBackupFilesDir, "yank-engine").apply { mkdirs() }

    fun marker(context: Context): File = File(root(context), "pack-$VERSION.done")

    /**
     * The pack that travels inside the APK as libenginepack.so, which the installer
     * extracts to the native library folder. Null when this build has none, and the
     * download path is used instead.
     */
    fun embeddedPack(context: Context): File? {
        val dir = runCatching { context.applicationInfo?.nativeLibraryDir }.getOrNull().orEmpty()
        if (dir.isBlank()) return null
        val file = File(dir, "libenginepack.so")
        return if (file.isFile && file.length() > 1_000_000L) file else null
    }

    fun isReady(context: Context): Boolean = marker(context).isFile

    fun assetFor(context: Context): Asset? {
        // nativeLibraryDir is the only reliable way to ask which ABI this install
        // is for; it can be null in a test harness, so never dereference it blindly.
        val dir = runCatching { context.applicationInfo?.nativeLibraryDir }.getOrNull().orEmpty()
        val abi = dir.substringAfterLast("/")
        return assets.firstOrNull { it.abi == abi } ?: assets.firstOrNull()
    }

    /** Fetch and unpack the engine once. Every step is visible; failure is loud. */
    fun ensure(context: Context) {
        if (busy) return
        val asset = assetFor(context) ?: run {
            publish(State(Phase.FAILED, "This phone's processor is not one Yank has an engine for."))
            return
        }
        // The engine ships inside the APK now, so there is nothing to download:
        // the pack is a native library the installer already put on disk.
        val embedded = embeddedPack(context)
        val cached = embedded ?: File(context.cacheDir, asset.name)
        val cachedOk = cached.isFile && (embedded != null || runCatching { sha256(cached) == asset.sha256 }.getOrDefault(false))
        if (isReady(context) && !cachedOk) {
            publish(State(Phase.READY, "Media engine ready", 100))
            return
        }
        busy = true
        publish(
            if (cachedOk) State(Phase.UNPACKING, "Unpacking the media engine…", 99)
            else State(Phase.DOWNLOADING, "Downloading the media engine (${asset.bytes / 1048576} MB, once)", 0, 0, asset.bytes)
        )
        Thread {
            try {
                if (!cachedOk) {
                    download(asset, cached) { done, total ->
                        val percent = if (total > 0) ((done * 100) / total).toInt() else 0
                        publish(State(Phase.DOWNLOADING, "Downloading the media engine", percent, done, total))
                    }
                    if (!cached.isFile) {
                        publish(State(Phase.FAILED, "The media engine is missing from this install. Tap retry."))
                        return@Thread
                    }
                    if (sha256(cached) != asset.sha256) {
                        cached.delete()
                        publish(State(Phase.FAILED, "The engine download was damaged. Tap retry."))
                        return@Thread
                    }
                }
                publish(State(Phase.UNPACKING, "Unpacking the media engine…", 99, asset.bytes, asset.bytes))
                unpack(context, cached, root(context))
                // Counting files does not prove CPython can find its own standard
                // library. Running it does, and that check decides whether this
                // engine is allowed to be called ready.
                publish(State(Phase.UNPACKING, "Checking the media engine…", 99, asset.bytes, asset.bytes))
                Runner.configure(context, root(context))
                val (ok, detail) = Runner.selfCheck()
                if (!ok) {
                    // Keep the downloaded pack so a retry re-unpacks instead of
                    // downloading 50 MB again, and never claim this is ready.
                    marker(context).delete()
                    publish(State(Phase.FAILED, "$detail Tap retry."))
                    return@Thread
                }
                if (embedded == null) cached.delete()
                marker(context).writeText("${asset.name}\n${asset.sha256}\n$detail\n")
                publish(State(Phase.READY, "Media engine ready ($detail)", 100, asset.bytes, asset.bytes))
            } catch (t: Throwable) {
                // Paths in the message: a failure here is about where files are
                // read from and written to, so say which is which.
                publish(
                    State(
                        Phase.FAILED,
                        "The media engine could not be installed: ${t.message ?: "unknown error"} " +
                            "(engine ${root(context)}, scratch ${scratchDir(context)}, " +
                            "pack ${embeddedPack(context)?.absolutePath ?: cached.absolutePath}). Tap retry."
                    )
                )
            } finally {
                busy = false
            }
        }.start()
    }

    /** Report a problem found after the pack looked ready, so the row can say it and offer Retry. */
    fun reportFailure(context: Context, text: String) {
        marker(context).delete()
        publish(State(Phase.FAILED, text))
    }

    private fun publish(next: State) {
        state = next
        listeners.forEach { runCatching { it() } }
    }

    private fun download(asset: Asset, target: File, onProgress: (Long, Long) -> Unit) {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("$BASE/${asset.name}").openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 60000
                instanceFollowRedirects = true
            }
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("the server answered ${connection.responseCode}")
            }
            val total = if (asset.bytes > 0) asset.bytes else connection.contentLengthLong
            var done = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        done += read
                        onProgress(done, total)
                    }
                }
            }
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Scratch space for unpacking. It must be in the app's own data: the pack
     * itself lives in nativeLibraryDir, which is inside the installed APK and
     * cannot be written to. Writing the scratch file next to the pack failed with
     * ENOENT on a real phone.
     */
    fun scratchDir(context: Context): File = File(context.cacheDir, "engine-unpack")

    private fun unpack(context: Context, pack: File, into: File) {
        val scratch = scratchDir(context)
        scratch.deleteRecursively()
        scratch.mkdirs()
        try {
            EngineUnpacker.unpack(pack, into, scratch)
        } finally {
            scratch.deleteRecursively()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
