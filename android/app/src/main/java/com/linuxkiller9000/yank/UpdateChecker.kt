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
        val prerelease: Boolean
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
        val wantSnapshot = snapshotBuild || prefs.snapshotsEnabled
        val releases = fetchReleases(prefs) ?: return null to "Could not reach the update feed."
        val candidate = releases.firstOrNull { it.prerelease == wantSnapshot }
            ?: return null to if (wantSnapshot) {
                "No snapshot builds published yet."
            } else {
                "No release builds published yet."
            }
        if (candidate.version == prefs.skippedVersion) {
            return null to "Version ${candidate.version} is skipped."
        }
        if (compare(candidate.version, current) <= 0) {
            return null to "Yank $current is the latest ${if (wantSnapshot) "snapshot" else "version"}."
        }
        return candidate to "Version ${candidate.version} is available."
    }

    private fun fetchReleases(prefs: Prefs): List<Release>? {
        val feed = prefs.updateFeedUrl
        if (feed.isNotBlank()) {
            val custom = fromCustomFeed(feed, prefs.updateToken)
            if (custom != null) return listOf(custom)
        }
        return fromGitHub(prefs.updateToken)
    }

    private fun fromGitHub(token: String): List<Release>? {
        val body = get(
            "https://api.github.com/repos/linuxkiller9000/yank-app/releases?per_page=10",
            token
        ) ?: return null
        return runCatching {
            val array = org.json.JSONArray(body)
            val releases = mutableListOf<Release>()
            for (i in 0 until array.length()) {
                val json = array.getJSONObject(i)
                val version = json.optString("tag_name").trim().removePrefix("v").removePrefix("V")
                if (version.isEmpty()) continue
                val apk = apkFrom(json) ?: continue
                releases.add(
                    Release(
                        version = version,
                        apkUrl = apk,
                        notes = json.optString("body"),
                        prerelease = json.optBoolean("prerelease", false)
                    )
                )
            }
            releases
        }.getOrNull()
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

    fun download(context: Context, release: Release): File? {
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
            connection.inputStream.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
            target
        } catch (t: Throwable) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Returns true when the system installer was opened, false when permission is still needed. */
    fun install(context: Context, file: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return false
        }
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            false
        }
    }

    /** 1 when [a] is newer than [b], 0 when equal, -1 when older. Numeric, never lexical. */
    fun compare(a: String, b: String): Int {
        val left = a.split('.', '-').mapNotNull { it.toIntOrNull() }
        val right = b.split('.', '-').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(left.size, right.size)) {
            val l = left.getOrElse(i) { 0 }
            val r = right.getOrElse(i) { 0 }
            if (l != r) return if (l > r) 1 else -1
        }
        return 0
    }
}
