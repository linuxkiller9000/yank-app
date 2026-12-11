package com.linuxkiller9000.yank

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self update for a sideloaded app.
 *
 * Android cannot install an APK silently without root or Play, so the honest
 * shape is: notice a newer release, download it, hand it to the system
 * installer, and let Android show its one confirmation prompt.
 *
 * The feed is the app's own GitHub releases by default. If the repo is private
 * the API answers 404, so a custom feed URL and an optional token can be set in
 * Preferences and the same path keeps working.
 */
object UpdateChecker {

    data class Release(
        val version: String,
        val apkUrl: String,
        val notes: String,
        val prerelease: Boolean,
        val sizeBytes: Long = 0L,
        val apkName: String = "",
        /** Delta patches published next to the APK, keyed "arm64:<from-version>". */
        val patchUrls: Map<String, String> = emptyMap()
    )

    fun currentVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (t: Throwable) {
        "0"
    }

    fun isSnapshotBuild(context: Context): Boolean =
        currentVersion(context).contains("snapshot", ignoreCase = true)

    /**
     * Informational only: says whether something newer exists in the channel this
     * build belongs to. It never installs anything by itself, and a version the
     * user skipped stays skipped.
     */
    fun check(context: Context, prefs: Prefs): Pair<Release?, String> {
        val current = currentVersion(context)
        val snapshotBuild = isSnapshotBuild(context)
        val releases = fetchReleases(prefs) ?: return null to "Could not reach the update feed."
        return choose(releases, current, snapshotBuild, prefs.skippedVersion)
    }

    /**
     * The channel is a property of the build, not a setting: a snapshot build is
     * offered the next snapshot, and a stable build only ever sees stable releases.
     * A snapshot build is matched by its tag rather than by the prerelease flag, so
     * a snapshot that was published without the flag still reaches snapshot users.
     */
    internal fun choose(
        releases: List<Release>,
        current: String,
        snapshotBuild: Boolean,
        skipped: String
    ): Pair<Release?, String> {
        val channel = releases.filter { release ->
            if (snapshotBuild) release.version.startsWith("snapshot-") else !release.prerelease
        }
        // The feed is not guaranteed to arrive newest-first, so the newest build is
        // chosen by version and never by its position in the list.
        val candidate = channel.maxWithOrNull { a, b -> compare(a.version, b.version) }
            ?: return null to if (snapshotBuild) {
                "No snapshot builds in the feed yet."
            } else {
                "No release builds in the feed yet."
            }
        if (candidate.version == skipped) {
            return null to "Version ${candidate.version} is skipped."
        }
        if (compare(candidate.version, current) <= 0) {
            return null to if (snapshotBuild) {
                "Yank $current is the newest snapshot. Pull down to check again."
            } else {
                "Yank $current is the latest version."
            }
        }
        return candidate to "Version ${candidate.version} is available."
    }

    /** What the updater asked for and what it got back, in a form a screenshot settles. */
    data class Diagnosis(val release: Release?, val message: String, val detail: String)

    fun diagnose(context: Context, prefs: Prefs): Diagnosis {
        val current = currentVersion(context)
        val snapshotBuild = isSnapshotBuild(context)
        val feed = if (prefs.updateFeedUrl.isNotBlank()) prefs.updateFeedUrl else feedUrl(1)
        val body = get(feed, prefs.updateToken)
        if (body == null) {
            return Diagnosis(
                null,
                "Could not reach the update feed.",
                "You are on $current\nAsked: $feed\nNo answer from the feed."
            )
        }
        val raw = runCatching { org.json.JSONArray(body).length() }.getOrDefault(-1)
        val releases = parseReleases(body)
        if (releases == null) {
            return Diagnosis(
                null,
                "The update feed could not be read.",
                "You are on $current\nAsked: $feed\nAnswered with $raw releases that could not be read."
            )
        }
        val channel = releases.filter { if (snapshotBuild) it.version.startsWith("snapshot-") else !it.prerelease }
        val newest = channel.maxWithOrNull { a, b -> compare(a.version, b.version) }
        val (release, message) = choose(releases, current, snapshotBuild, prefs.skippedVersion)
        val detail = buildString {
            append("You are on ").append(current)
            append(if (snapshotBuild) " (snapshot build)" else " (release build)")
            append("\nAsked: ").append(feed)
            append("\nGot ").append(raw).append(" releases, ").append(channel.size)
            append(if (snapshotBuild) " in the snapshot channel" else " in the release channel")
            append("\nNewest there: ").append(newest?.version ?: "none")
            append("\n").append(message)
            if (release != null) {
                append("\nOffer: ").append(release.version)
                if (release.sizeBytes > 0) append(" · ").append(Media.humanSize(release.sizeBytes))
            }
        }
        return Diagnosis(release, message, detail)
    }

    private fun fetchReleases(prefs: Prefs): List<Release>? {
        val feed = prefs.updateFeedUrl
        if (feed.isNotBlank()) {
            val custom = fromCustomFeed(feed, prefs.updateToken)
            if (custom != null) return listOf(custom)
        }
        return fromGitHub(prefs.updateToken)
    }

    private fun fromGitHub(token: String): List<Release>? = fetchAll(token)

    /** Every page of the real feed, through the same path the app uses. */
    internal fun fetchAll(token: String): List<Release>? {
        // The feed returns releases in tag order, not newest-first, so a snapshot
        // build's releases can sit many entries down. One page of ten was enough
        // to hide every snapshot behind the release tags; read every page instead.
        val all = mutableListOf<Release>()
        for (page in 1..5) {
            val body = get(feedUrl(page), token) ?: break
            val count = runCatching { org.json.JSONArray(body).length() }.getOrDefault(0)
            all += parseReleases(body) ?: emptyList()
            if (count < PER_PAGE) break
        }
        return all.ifEmpty { null }
    }

    private const val PER_PAGE = 100

    internal fun feedUrl(page: Int): String =
        "https://api.github.com/repos/linuxkiller9000/yank-app/releases?per_page=$PER_PAGE&page=$page"

    /** Split out so the feed parsing can be tested against the real API's shape. */
    internal fun parseReleases(body: String): List<Release>? {
        return runCatching {
            val array = org.json.JSONArray(body)
            val releases = mutableListOf<Release>()
            for (i in 0 until array.length()) {
                val json = array.getJSONObject(i)
                val version = json.optString("tag_name").trim().removePrefix("v").removePrefix("V")
                if (version.isEmpty()) continue
                val apk = apkFrom(json) ?: continue
                val (size, name) = sizeFrom(json)
                val patches = patchesFrom(json)
                releases.add(
                    Release(
                        version = version,
                        apkUrl = apk,
                        notes = json.optString("body"),
                        prerelease = json.optBoolean("prerelease", false),
                        sizeBytes = size,
                        apkName = name,
                        patchUrls = patches
                    )
                )
            }
            releases
        }.getOrNull()
    }

    /** Assets named delta-<from>-to-<to>-<abi>.patch, keyed "abi:<from>". */
    private fun patchesFrom(json: JSONObject): Map<String, String> {
        val assets = json.optJSONArray("assets") ?: return emptyMap()
        val pattern = Regex("^delta-(.+?)-to-(.+?)-(arm64|armv7)\\.patch$")
        val found = mutableMapOf<String, String>()
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            val match = pattern.find(name) ?: continue
            val (from, _, abi) = match.destructured
            found["$abi:$from"] = asset.optString("browser_download_url")
        }
        return found
    }

    private fun sizeFrom(json: JSONObject): Pair<Long, String> {
        val assets = json.optJSONArray("assets") ?: return 0L to ""
        var best: Pair<Long, String> = 0L to ""
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val size = asset.optLong("size", 0L)
            if (best.first == 0L || name.contains("arm64", ignoreCase = true)) best = size to name
        }
        return best
    }

    private fun apkFrom(json: JSONObject): String? {
        val assets = json.optJSONArray("assets") ?: return null
        var fallback: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val url = asset.optString("browser_download_url")
            if (fallback == null) fallback = url
            if (name.contains("arm64", ignoreCase = true)) return url
        }
        return fallback
    }

    /** A plain JSON feed: {"version":"0.2.0","apk":"https://…/yank.apk","notes":"…"} */
    private fun fromCustomFeed(feed: String, token: String): Release? {
        val body = get(feed, token) ?: return null
        return runCatching {
            val json = JSONObject(body)
            val version = (json.optString("version").ifBlank { json.optString("tag_name") })
                .trim().removePrefix("v").removePrefix("V")
            val apk = json.optString("apk").ifBlank { json.optString("apk_url") }
            if (version.isEmpty() || apk.isEmpty()) return null
            Release(
                version = version,
                apkUrl = apk,
                notes = json.optString("notes").ifBlank { json.optString("body") },
                prerelease = json.optBoolean("prerelease", false)
            )
        }.getOrNull()
    }

    private fun get(url: String, token: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000
                readTimeout = 12000
                setRequestProperty("Accept", "application/vnd.github+json")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (t: Throwable) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Check that what landed on disk is really this app: same package name, same
     * signing certificate as the copy already installed, and the size the release
     * said it would be. Returns null when it is good, or a reason when it is not.
     */
    /** Copies the update file somewhere the user can install it from by hand. */
    fun saveToDownloads(context: Context, file: File): String? = runCatching {
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/Yank")
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = android.provider.MediaStore.Downloads.getContentUri(
            android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
        )
        val uri = resolver.insert(collection, values) ?: return null
        val written = resolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out) }
            true
        } ?: false
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        values.clear()
        values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
        runCatching { resolver.update(uri, values, null, null) }
        "Download/Yank/${file.name}"
    }.getOrNull()

    fun verify(context: Context, file: File, release: Release, checkSize: Boolean = true): String? {
        if (!file.isFile || file.length() == 0L) return "The download was empty."
        if (checkSize && release.sizeBytes > 0 && file.length() != release.sizeBytes) {
            return "The file is the wrong size (${file.length()} bytes, expected ${release.sizeBytes})."
        }
        val flags = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return "That file is not a readable Android app."
        if (archive.packageName != context.packageName) {
            return "That file is a different app (${archive.packageName})."
        }
        val mine = context.packageManager.getPackageInfo(context.packageName, flags)
        fun certs(info: android.content.pm.PackageInfo): Set<String> {
            val signers = info.signingInfo ?: return emptySet()
            val array = if (signers.hasMultipleSigners()) signers.apkContentsSigners else signers.signingCertificateHistory
            return array.map { it.toCharsString().hashCode().toString() + it.hashCode() }.toSet()
        }
        return if (certs(archive) == certs(mine)) null else "That file is not signed with Yank's key."
    }

    fun download(context: Context, release: Release, onProgress: (Long, Long) -> Unit = { _, _ -> }): File? {
        var connection: HttpURLConnection? = null
        return try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "yank-${release.version}.apk")
            connection = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 60000
                instanceFollowRedirects = true
            }
            if (connection.responseCode !in 200..299) return null
            val total = if (release.sizeBytes > 0) release.sizeBytes else connection.contentLengthLong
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
            target
        } catch (t: Throwable) {
            runCatching { File(context.cacheDir, "updates").listFiles()?.forEach { it.delete() } }
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Why Android would refuse this file, or null when it is a genuine upgrade.
     * A snapshot's installed name and its tag are different strings, so the version
     * code is the honest comparison.
     */
    fun versionBlocker(context: Context, file: File): String? {
        val flags = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return "That file is not a readable Android app."
        if (archive.packageName != context.packageName) {
            return "That file is a different app (${archive.packageName})."
        }
        val mine = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
            ?: return null
        val newCode = archive.longVersionCode
        val nowCode = mine.longVersionCode
        return if (newCode <= nowCode) {
            "Android will not install ${archive.versionName} over ${mine.versionName}: " +
                "its version code is $newCode and the installed one is $nowCode."
        } else {
            null
        }
    }

    /** What happened when we tried to hand the file to Android's installer. */
    sealed class InstallResult {
        data object Opened : InstallResult()
        data object NeedsPermission : InstallResult()
        data class Failed(val reason: String) : InstallResult()
    }

    fun install(context: Context, file: File): InstallResult {
        if (!file.isFile || file.length() == 0L) {
            return InstallResult.Failed("The downloaded file is gone. Tap retry to download it again.")
        }
        // Android refuses to install an APK whose version code is not higher than the
        // installed one, and it does it quietly from the user's side. Say it here.
        val blocker = versionBlocker(context, file)
        if (blocker != null) return InstallResult.Failed(blocker)
        if (!context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = runCatching { context.startActivity(intent) }.isSuccess
            return if (opened) {
                InstallResult.NeedsPermission
            } else {
                InstallResult.Failed("This phone would not open its \"install unknown apps\" screen. Open Settings, Apps, Yank, and allow installs there.")
            }
        }
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (t: Throwable) {
            return InstallResult.Failed("Yank could not share the file with the installer: ${t.message ?: "unknown error"}")
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val target = context.packageManager.resolveActivity(intent, 0)
        if (target == null) {
            return InstallResult.Failed("This phone has no app that installs packages. Install the APK from your file manager instead.")
        }
        return try {
            context.startActivity(intent)
            InstallResult.Opened
        } catch (t: Throwable) {
            InstallResult.Failed("The installer would not open: ${t.message ?: "unknown error"}")
        }
    }

    /**
     * The numeric parts of a version. A tag says "snapshot-0.5.5" and the installed
     * app says "0.5.5-snapshot.1" for the same build, so the channel prefix and the
     * build suffix come off before anything is compared.
     */
    internal fun numbers(version: String): List<Int> {
        val cleaned = version.trim()
            .removePrefix("v").removePrefix("V")
            .removePrefix("snapshot-")
            .substringBefore("-snapshot")
            .substringBefore("-debug")
        return cleaned.split('.', '-').mapNotNull { it.toIntOrNull() }
    }

    /** 1 when [a] is newer than [b], 0 when equal, -1 when older. Numeric, never lexical. */
    fun compare(a: String, b: String): Int {
        val left = numbers(a)
        val right = numbers(b)
        for (i in 0 until maxOf(left.size, right.size)) {
            val l = left.getOrElse(i) { 0 }
            val r = right.getOrElse(i) { 0 }
            if (l != r) return if (l > r) 1 else -1
        }
        return 0
    }
}
