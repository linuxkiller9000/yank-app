package com.linuxkiller9000.yank

import android.content.Context
import android.webkit.CookieManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns the cookies a WebView login leaves behind into the Netscape cookies.txt
 * file that yt-dlp reads through --cookies. Signing in to a second site adds to
 * the same file instead of replacing it, because yt-dlp reads one file.
 */
object Cookies {

    private const val HEADER = "# Netscape HTTP Cookie File"

    fun write(context: Context, prefs: Prefs, entry: Sites.Entry): Int {
        val manager = CookieManager.getInstance()
        manager.flush()

        val expiry = (System.currentTimeMillis() / 1000L) + 180L * 24 * 60 * 60
        val rows = LinkedHashMap<String, String>()

        fun harvest(url: String, domain: String) {
            val raw = manager.getCookie(url) ?: return
            for (piece in raw.split(";")) {
                val trimmed = piece.trim()
                if (trimmed.isEmpty()) continue
                val eq = trimmed.indexOf('=')
                if (eq <= 0) continue
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isEmpty()) continue
                val key = "$domain\t$name"
                if (rows.containsKey(key)) continue
                rows[key] = listOf(domain, "TRUE", "/", "TRUE", expiry.toString(), name, value).joinToString("\t")
            }
        }

        entry.hosts.forEach { host ->
            harvest("https://$host/", ".$host")
            harvest("https://www.$host/", ".$host")
            harvest("https://m.$host/", ".$host")
        }
        // A YouTube sign-in is a Google sign-in: the cookies that settle yt-dlp's
        // checks live on google.com, not youtube.com.
        if (entry.hosts.any { it.contains("youtube") || it == "youtu.be" }) {
            harvest("https://accounts.google.com/", ".google.com")
            harvest("https://www.google.com/", ".google.com")
            harvest("https://google.com/", ".google.com")
        }

        if (rows.isEmpty()) return 0

        val file = File(context.filesDir, "cookies.txt")
        val existing = if (file.isFile) file.readLines() else emptyList()
        val merged = LinkedHashMap<String, String>()
        for (line in existing) {
            if (line.isBlank() || line.startsWith("#")) continue
            val parts = line.split("\t")
            if (parts.size < 7) continue
            merged["${parts[0]}\t${parts[5]}"] = line
        }
        merged.putAll(rows)

        val stamp = SimpleDateFormat("d MMM yyyy HH:mm", Locale.US).format(Date())
        file.writeText(
            buildString {
                append(HEADER).append('\n')
                append("# Written by Yank on ").append(stamp).append('\n')
                append('\n')
                merged.values.forEach { append(it).append('\n') }
            }
        )

        prefs.cookiesPath = file.absolutePath
        prefs.cookiesLabel = "Signed in to ${entry.name} (${merged.size} cookies, ${merged.size - rows.size} from before)"
        if (rows.size == merged.size) {
            prefs.cookiesLabel = "Signed in to ${entry.name} (${rows.size} cookies)"
        }
        return rows.size
    }

    /**
     * The same sign-in as one Cookie header, for the native extractor: it asks the
     * site with the browser's own cookies instead of a cookies.txt file.
     */
    fun headerFor(context: Context, url: String): String? {
        val manager = CookieManager.getInstance()
        val host = Links.host(url)
        if (host.isEmpty()) return null
        val merged = LinkedHashMap<String, String>()
        listOf(url, "https://$host/", "https://www.$host/", "https://m.$host/").forEach { candidate ->
            val raw = runCatching { manager.getCookie(candidate) }.getOrNull() ?: return@forEach
            raw.split(";").forEach { piece ->
                val trimmed = piece.trim()
                val eq = trimmed.indexOf('=')
                if (eq > 0) merged[trimmed.substring(0, eq).trim()] = trimmed.substring(eq + 1).trim()
            }
        }
        if (merged.isEmpty()) return null
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun forget(context: Context, prefs: Prefs) {
        File(context.filesDir, "cookies.txt").delete()
        prefs.cookiesPath = ""
        prefs.cookiesLabel = ""
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}
