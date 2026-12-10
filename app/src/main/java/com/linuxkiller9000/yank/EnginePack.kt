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

    fun isReady(context: Context): Boolean = marker(context).isFile

    fun assetFor(context: Context): Asset? {
        val abis = context.applicationInfo.nativeLibraryDir.substringAfterLast("/")
        return assets.firstOrNull { it.abi == abis } ?: assets.firstOrNull()
    }

    /** Fetch and unpack the engine once. Every step is visible; failure is loud. */
    fun ensure(context: Context) {
        if (busy) return
        if (isReady(context)) {
            publish(State(Phase.READY, "Media engine ready", 100))
            return
        }
        val asset = assetFor(context) ?: run {
            publish(State(Phase.FAILED, "This phone's processor is not one Yank has an engine for."))
            return
        }
        busy = true
        publish(State(Phase.DOWNLOADING, "Downloading the media engine (${asset.bytes / 1048576} MB, once)", 0, 0, asset.bytes))
        Thread {
            val target = File(context.cacheDir, asset.name)
            try {
                download(asset, target) { done, total ->
                    val percent = if (total > 0) ((done * 100) / total).toInt() else 0
                    publish(State(Phase.DOWNLOADING, "Downloading the media engine", percent, done, total))
                }
                if (!target.isFile) {
                    publish(State(Phase.FAILED, "The media engine download did not finish. Tap retry."))
                    return@Thread
                }
                if (sha256(target) != asset.sha256) {
                    target.delete()
                    publish(State(Phase.FAILED, "The engine download was damaged. Tap retry."))
                    return@Thread
                }
                publish(State(Phase.UNPACKING, "Unpacking the media engine…", 99, asset.bytes, asset.bytes))
                unpack(target, root(context))
                target.delete()
                marker(context).writeText("${asset.name}\n${asset.sha256}\n")
                publish(State(Phase.READY, "Media engine ready", 100, asset.bytes, asset.bytes))
            } catch (t: Throwable) {
                publish(State(Phase.FAILED, "The media engine could not be installed: ${t.message ?: "unknown error"}. Tap retry."))
            } finally {
                busy = false
            }
        }.start()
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

    private fun unpack(pack: File, into: File) {
        ZipInputStream(pack.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name
                val destination = when (name) {
                    "python.zip" -> File(into, "python")
                    "ffmpeg.zip" -> File(into, "ffmpeg")
                    "yt-dlp" -> File(into, "yt-dlp")
                    else -> null
                }
                if (destination == null) continue
                if (name.endsWith(".zip")) {
                    destination.deleteRecursively()
                    destination.mkdirs()
                    ZipInputStream(zip).use { inner ->
                        while (true) {
                            val innerEntry = inner.nextEntry ?: break
                            if (innerEntry.isDirectory) continue
                            val file = File(destination, innerEntry.name)
                            file.parentFile?.mkdirs()
                            file.outputStream().use { out -> inner.copyTo(out) }
                        }
                    }
                    destination.setLastModified(entry.time)
                } else {
                    destination.outputStream().use { out -> zip.copyTo(out) }
                    destination.setExecutable(true)
                }
            }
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
