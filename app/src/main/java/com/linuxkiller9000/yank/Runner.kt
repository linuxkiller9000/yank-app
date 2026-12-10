package com.linuxkiller9000.yank

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs yt-dlp through the bundled CPython, with the media engine unpacked in the
 * app's own data directory instead of inside the APK. That is what keeps an
 * update a few megabytes rather than sixty, and it lets the engine update on its
 * own without touching the app.
 */
object Runner {

    class Request(val url: String) {
        private val args = mutableListOf<String>()
        fun addOption(name: String) { args += name }
        fun addOption(name: String, value: String) { args += name; args += value }
        fun toArgs(): List<String> = args.toList()
    }

    data class Response(val out: String?, val exitCode: Int)

    private val procs = ConcurrentHashMap<String, Process>()

    @Volatile private var pythonBin = ""
    @Volatile private var pythonRoot = ""
    @Volatile private var pythonHome = ""
    @Volatile private var ffmpegDir = ""
    @Volatile private var ffmpegBin = ""
    @Volatile private var ytdlpPath = ""
    @Volatile private var cacheDir = ""
    @Volatile private var tmpDir = ""
    @Volatile private var nativeDir = ""

    fun configure(context: Context, engineRoot: File) {
        nativeDir = runCatching { context.applicationInfo?.nativeLibraryDir }.getOrNull().orEmpty()
        // Android only lets an app execute files from its native library folder,
        // never from its own writable data folder. So the two executables stay in
        // the APK as lib*.so, and only data (the Python stdlib, ffmpeg's shared
        // libraries, the yt-dlp script) lives in the engine folder.
        pythonBin = File(nativeDir, "libpython.so").absolutePath
        ffmpegBin = File(nativeDir, "libffmpeg.so").absolutePath
        // The pack's python.zip has a top-level usr/ directory, so the tree that
        // CPython calls its home is <root>/python/usr: from there it computes
        // lib/python3.12 for the standard library. Pointing PYTHONHOME at
        // <root>/python made it look for <root>/python/lib/python3.12, which does
        // not exist, and the interpreter died with "No module named 'encodings'".
        pythonRoot = File(engineRoot, "python").absolutePath
        pythonHome = pythonHomeFor(engineRoot).absolutePath
        ffmpegDir = File(engineRoot, "ffmpeg").absolutePath
        ytdlpPath = File(engineRoot, "yt-dlp").absolutePath
        cacheDir = File(context.cacheDir, "yt-dlp-cache").apply { mkdirs() }.absolutePath
        tmpDir = context.cacheDir.absolutePath
    }

    fun available(): Boolean =
        pythonBin.isNotBlank() && File(pythonBin).isFile &&
            ffmpegBin.isNotBlank() && File(ffmpegBin).isFile &&
            File(ytdlpPath).isFile && File(pythonHome, "lib/python3.12").isDirectory &&
            File(ffmpegDir, "usr/lib").isDirectory

    private fun engineEnv(): Map<String, String> = mapOf(
        "PYTHONHOME" to pythonHome,
        "LD_LIBRARY_PATH" to "$pythonHome/lib:$ffmpegDir/usr/lib",
        "SSL_CERT_FILE" to "$pythonHome/etc/tls/cert.pem",
        "PATH" to "$nativeDir:/system/bin",
        "TMPDIR" to tmpDir,
        "HOME" to tmpDir,
        "LANG" to "C.UTF-8"
    )

    /** The directory CPython must see as PYTHONHOME for a pack unpacked at [engineRoot]. */
    fun pythonHomeFor(engineRoot: File): File = File(File(engineRoot, "python"), "usr")

    /**
     * Prove the engine can actually start before anything is queued. Counting
     * unpacked files does not prove CPython can find its own standard library;
     * running it does. Returns (ok, version or the exact error text).
     */
    fun selfCheck(): Pair<Boolean, String> {
        if (!available()) return false to "The media engine files are missing."
        val stdlib = runCapture(listOf(pythonBin, "-c", "import encodings, sys; sys.stdout.write(sys.version)"))
        if (stdlib.first != 0) {
            // Carry the paths in the message: the next report of this failing should
            // not need another round trip to find out where the interpreter looked.
            return false to "The Python engine could not start: ${firstProblem(stdlib.second)} " +
                "(PYTHONHOME=$pythonHome, stdlib=${File(pythonHome, "lib/python3.12").absolutePath}, " +
                "present=${File(pythonHome, "lib/python3.12/encodings").isDirectory})"
        }
        val engine = runCapture(listOf(pythonBin, ytdlpPath, "--version"))
        if (engine.first != 0) {
            return false to "The download engine could not start: ${firstProblem(engine.second)}"
        }
        val version = engine.second.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
        return true to version
    }

    private fun firstProblem(output: String): String {
        val line = output.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("Traceback") }
            ?: "no output"
        return line.take(180)
    }

    private fun runCapture(argv: List<String>): Pair<Int, String> {
        return runCatching {
            val builder = ProcessBuilder(argv)
            builder.redirectErrorStream(true)
            builder.environment().putAll(engineEnv())
            val process = builder.start()
            val text = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor() to text
        }.getOrElse { -1 to (it.message ?: "could not start") }
    }

    fun version(): String {
        if (!available()) return ""
        return runCatching {
            val builder = ProcessBuilder(listOf(pythonBin, ytdlpPath, "--version"))
            builder.redirectErrorStream(true)
            builder.environment().putAll(engineEnv())
            val process = builder.start()
            val text = process.inputStream.bufferedReader().use { it.readText() }.trim()
            process.waitFor()
            text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        }.getOrDefault("")
    }

    fun execute(request: Request, processId: String, onLine: (Float, Long, String) -> Unit): Response {
        val argv = mutableListOf(pythonBin, ytdlpPath)
        // yt-dlp accepts the binary itself here, which is what keeps ffmpeg
        // executable on Android 10 and later.
        argv += listOf("--ffmpeg-location", ffmpegBin, "--cache-dir", cacheDir)
        argv += request.toArgs()
        argv += request.url
        val builder = ProcessBuilder(argv)
        builder.redirectErrorStream(true)
        builder.environment().putAll(engineEnv())
        val process = builder.start()
        procs[processId] = process
        val collected = StringBuilder()
        return try {
            process.inputStream.bufferedReader().forEachLine { line ->
                if (collected.length < 200_000) collected.append(line).append('\n')
                val percent = percentOf(line)
                val bytes = sizeOf(line)
                onLine(percent, bytes, line)
            }
            Response(collected.toString(), process.waitFor())
        } finally {
            procs.remove(processId)
        }
    }

    fun destroy(processId: String) {
        procs.remove(processId)?.let { runCatching { it.destroy() } }
    }

    /** "[download]  42.3% of 10.00MiB at 1.2MiB/s" -> 42.3 */
    private fun percentOf(line: String): Float {
        if (!line.contains("[download]")) return -1f
        val match = Regex("""\s(\d{1,3}(?:\.\d+)?)%""").find(line) ?: return -1f
        return match.groupValues[1].toFloatOrNull() ?: -1f
    }

    /** The total size on the same line, in bytes. */
    private fun sizeOf(line: String): Long {
        val match = Regex("""of\s+~?\s*([\d.]+)([KMGT]i?B)""").find(line) ?: return 0L
        val value = match.groupValues[1].toDoubleOrNull() ?: return 0L
        val unit = match.groupValues[2].first()
        val factor = when (unit) {
            'K' -> 1024.0
            'M' -> 1024.0 * 1024
            'G' -> 1024.0 * 1024 * 1024
            'T' -> 1024.0 * 1024 * 1024 * 1024
            else -> 1.0
        }
        return (value * factor).toLong()
    }
}
