package com.linuxkiller9000.yank

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The small update path: take the APK that is already installed, apply a patch the
 * release publishes next to it, and hand the rebuilt file to the installer.
 *
 * A delta is only ever an optimisation. Anything unexpected - no patch for this
 * build, a download that fails, a patch that will not apply, a rebuilt file that is
 * not this app at this version with this key - falls back to the full APK, and the
 * screen says which path it took.
 */
object DeltaUpdate {

    data class Outcome(val file: File?, val note: String)

    fun abiKey(): String =
        if (android.os.Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }) "arm64" else "armv7"

    /** The APK the system installed, which is what a patch has to be built from. */
    fun installedApk(context: Context): File? =
        runCatching { File(context.applicationInfo.sourceDir) }.getOrNull()

    fun patchUrl(release: UpdateChecker.Release, from: String): String? =
        release.patchUrls["${abiKey()}:$from"]

    fun attempt(
        context: Context,
        release: UpdateChecker.Release,
        url: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Outcome {
        val from = UpdateChecker.currentVersion(context)
        val installed = installedApk(context)
            ?: return Outcome(null, "Could not read the installed app file.")
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val patch = File(dir, "delta-${release.version}-${abiKey()}.patch")
        val rebuilt = File(dir, "delta-${release.version}-${abiKey()}.apk")
        rebuilt.delete()
        if (!download(url, patch, onProgress)) {
            patch.delete()
            return Outcome(null, "The patch download failed.")
        }
        val patchBytes = patch.length()
        try {
            Patcher.apply(installed, patch, rebuilt)
        } catch (t: Throwable) {
            patch.delete()
            rebuilt.delete()
            return Outcome(null, "The patch would not apply: ${t.message ?: "unknown error"}")
        }
        patch.delete()
        val problem = verify(context, rebuilt, release)
        if (problem != null) {
            rebuilt.delete()
            return Outcome(null, problem)
        }
        return Outcome(
            rebuilt,
            "Rebuilt ${release.version} from $from with a ${Media.humanSize(patchBytes)} patch instead of a full download."
        )
    }

    /** Same checks as a full download, minus the size, which only the full asset declares. */
    private fun verify(context: Context, file: File, release: UpdateChecker.Release): String? {
        if (!file.isFile || file.length() == 0L) return "The rebuilt file is empty."
        val problem = UpdateChecker.verify(context, file, release, checkSize = false)
        if (problem != null) return problem
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return "The rebuilt file is not a readable Android app."
        // A snapshot's installed version name carries its build suffix, so the tag and
        // the file's own version name are not the same string. The version code is the
        // honest test that this is a newer build of this app.
        if (archive.versionName == UpdateChecker.currentVersion(context)) {
            return "The rebuilt file is the same build that is installed."
        }
        val mine = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        }.getOrDefault(0L)
        if (archive.longVersionCode <= mine) {
            return "The rebuilt file is not newer than what is installed."
        }
        return null
    }

    private fun download(url: String, target: File, onProgress: (Long, Long) -> Unit): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 60000
                instanceFollowRedirects = true
            }
            if (connection.responseCode !in 200..299) {
                target.delete()
                return false
            }
            val total = connection.contentLengthLong
            var done = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        done += read
                        onProgress(done, total)
                    }
                }
            }
            target.isFile && target.length() > 0
        } catch (t: Throwable) {
            target.delete()
            false
        } finally {
            connection?.disconnect()
        }
    }
}
