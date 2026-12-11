package com.linuxkiller9000.yank

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Cookies he brings himself: pasted for one site, or imported from a cookies.txt file.
 *
 * Android does not let one app read another app's cookie store, and a browser's store is
 * encrypted anyway, so the honest ways to carry a sign-in into Yank are the ones here: a
 * cookie string he copies out of a browser, or a Netscape cookies.txt he exports and
 * shares into the app. They are kept per site, survive a restart, and are used on top of
 * whatever the built-in sign-in stored rather than replacing it.
 */
object CookieStore {

    private const val KEY = "pasted_cookies"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("yank_cookies", Context.MODE_PRIVATE)

    fun all(context: Context): Map<String, String> = runCatching {
        val raw = prefs(context).getString(KEY, null) ?: return emptyMap()
        val json = JSONObject(raw)
        json.keys().asSequence().associateWith { json.optString(it) }
            .filterValues { it.isNotBlank() }
    }.getOrDefault(emptyMap())

    fun put(context: Context, host: String, cookie: String) {
        val cleanHost = host.lowercase().trim().removePrefix("www.").removePrefix(".")
        if (cleanHost.isBlank()) return
        val merged = all(context).toMutableMap()
        val existing = merged[cleanHost].orEmpty()
        merged[cleanHost] = PageCookies.merge(existing, normalise(cookie))
        val json = JSONObject()
        merged.forEach { (site, value) -> json.put(site, value) }
        prefs(context).edit().putString(KEY, json.toString()).apply()
        writeNetscape(context)
    }

    fun remove(context: Context, host: String) {
        val merged = all(context).toMutableMap()
        merged.remove(host.lowercase().trim().removePrefix("www.").removePrefix("."))
        val json = JSONObject()
        merged.forEach { (site, value) -> json.put(site, value) }
        prefs(context).edit().putString(KEY, json.toString()).apply()
        writeNetscape(context)
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).apply()
        netscapeFile(context).delete()
    }

    /** The cookies that belong to this URL's site, if he pasted or imported any. */
    fun forUrl(context: Context, url: String): String? {
        val host = Links.host(url)
        if (host.isEmpty()) return null
        val site = Cookies.siteBase(host)
        val stored = all(context)
        val direct = stored[site] ?: stored[host]
        if (direct != null) return direct
        // A subdomain entry still counts for its site: m.instagram.com covers instagram.com.
        return stored.entries.firstOrNull { (key, _) -> host == key || host.endsWith(".$key") }?.value
    }

    /** "a=1; b=2" cleaned up: trimmed, no empty pairs, no duplicates by name. */
    internal fun normalise(raw: String): String {
        val pieces = raw.replace("\n", ";").split(';').map { it.trim() }.filter { it.contains('=') }
        val byName = LinkedHashMap<String, String>()
        pieces.forEach { piece ->
            val name = piece.substringBefore('=').trim()
            if (name.isNotEmpty()) byName[name] = piece
        }
        return byName.values.joinToString("; ")
    }

    /**
     * A Netscape cookies.txt, as every browser exports it: tab separated, domain in the
     * first column, name and value in the last two. Lines starting with # are comments.
     */
    internal fun parseNetscape(text: String): Map<String, String> {
        val bySite = LinkedHashMap<String, MutableList<String>>()
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val fields = trimmed.split('\t')
            if (fields.size < 7) return@forEach
            val domain = fields[0].trim().removePrefix(".").removePrefix("#HttpOnly_").lowercase()
            val name = fields[5].trim()
            val value = fields[6].trim()
            if (domain.isEmpty() || name.isEmpty()) return@forEach
            val site = Cookies.siteBase(domain)
            bySite.getOrPut(site) { mutableListOf() }.add("$name=$value")
        }
        return bySite.mapValues { (_, pairs) -> normalise(pairs.joinToString("; ")) }
    }

    /** Import a cookies.txt he shared into the app; returns the sites it covered. */
    fun importNetscape(context: Context, text: String): Map<String, String> {
        val parsed = parseNetscape(text)
        parsed.forEach { (site, cookie) -> put(context, site, cookie) }
        return parsed
    }

    /** The same cookies in Netscape form, which is the only form yt-dlp reads. */
    fun netscapeFile(context: Context): File = File(context.filesDir, "pasted-cookies.txt")

    fun writeNetscape(context: Context) {
        val file = netscapeFile(context)
        val lines = mutableListOf("# Netscape HTTP Cookie File", "# Written by Yank from cookies he pasted or imported")
        all(context).forEach { (site, cookie) ->
            cookie.split(';').map { it.trim() }.filter { it.contains('=') }.forEach { pair ->
                val name = pair.substringBefore('=').trim()
                val value = pair.substringAfter('=').trim()
                lines.add(listOf(site, "TRUE", "/", "TRUE", "0", name, value).joinToString("\t"))
            }
        }
        runCatching { file.writeText(lines.joinToString("\n")) }
    }
}
