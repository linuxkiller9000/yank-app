package com.linuxkiller9000.yank

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("yank", Context.MODE_PRIVATE)

    var mode: Engine.Mode
        get() = if (sp.getString("mode", "audio") == "video") Engine.Mode.VIDEO else Engine.Mode.AUDIO
        set(value) = sp.edit().putString("mode", if (value == Engine.Mode.VIDEO) "video" else "audio").apply()

    var audioFormat: String
        get() = sp.getString("audio_format", "m4a") ?: "m4a"
        set(value) = sp.edit().putString("audio_format", value).apply()

    var audioQuality: String
        get() = sp.getString("audio_quality", "192") ?: "192"
        set(value) = sp.edit().putString("audio_quality", value).apply()

    var videoQuality: String
        get() = sp.getString("video_quality", "1080") ?: "1080"
        set(value) = sp.edit().putString("video_quality", value).apply()

    var darkTheme: Boolean
        get() = sp.getBoolean("dark", false)
        set(value) = sp.edit().putBoolean("dark", value).apply()

    var audioFolder: String
        get() = sp.getString("audio_folder", "Music/Yank") ?: "Music/Yank"
        set(value) = sp.edit().putString("audio_folder", value).apply()

    var videoFolder: String
        get() = sp.getString("video_folder", "Movies/Yank") ?: "Movies/Yank"
        set(value) = sp.edit().putString("video_folder", value).apply()

    var updateFeedUrl: String
        get() = sp.getString("update_feed", "") ?: ""
        set(value) = sp.edit().putString("update_feed", value).apply()

    var updateToken: String
        get() = sp.getString("update_token", "") ?: ""
        set(value) = sp.edit().putString("update_token", value).apply()

    var cookiesPath: String
        get() = sp.getString("cookies_path", "") ?: ""
        set(value) = sp.edit().putString("cookies_path", value).apply()

    var cookiesLabel: String
        get() = sp.getString("cookies_label", "") ?: ""
        set(value) = sp.edit().putString("cookies_label", value).apply()

    var snapshotsEnabled: Boolean
        get() = sp.getBoolean("snapshots", false)
        set(value) = sp.edit().putBoolean("snapshots", value).apply()

    /** off, english, or all: whether a video download also embeds subtitles. */
    var subtitles: String
        get() = sp.getString("subtitles", "off") ?: "off"
        set(value) = sp.edit().putString("subtitles", value).apply()

    /**
     * The last clipboard link the app offered. Kept so the same link is offered once
     * and not again every time Yank comes back to the front.
     */
    var clipboardOffer: String
        get() = sp.getString("clipboard_offer", "") ?: ""
        set(value) = sp.edit().putString("clipboard_offer", value).apply()

    /** How many downloads may run at once: 1 to 3. */
    var concurrency: Int
        get() = sp.getInt("concurrency", 1)
        set(value) = sp.edit().putInt("concurrency", value.coerceIn(1, 3)).apply()

    /** A verified update APK waiting for the installer, so a restart does not lose it. */
    var readyUpdatePath: String
        get() = sp.getString("ready_update_path", "") ?: ""
        set(value) = sp.edit().putString("ready_update_path", value).apply()

    var readyUpdateVersion: String
        get() = sp.getString("ready_update_version", "") ?: ""
        set(value) = sp.edit().putString("ready_update_version", value).apply()

    var lastEngineCheck: Long
        get() = sp.getLong("engine_check", 0L)
        set(value) = sp.edit().putLong("engine_check", value).apply()

    var skippedVersion: String
        get() = sp.getString("skipped_version", "") ?: ""
        set(value) = sp.edit().putString("skipped_version", value).apply()

    fun folderFor(mode: Engine.Mode): String = if (mode == Engine.Mode.VIDEO) videoFolder else audioFolder

    fun history(): MutableList<HistoryEntry> {
        val raw = sp.getString("history", "[]") ?: "[]"
        val list = mutableListOf<HistoryEntry>()
        runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                list.add(
                    HistoryEntry(
                        title = o.optString("title"),
                        uri = o.optString("uri"),
                        mime = o.optString("mime"),
                        whenText = o.optString("when"),
                        sizeText = o.optString("size"),
                        video = o.optBoolean("video"),
                        detail = o.optString("detail"),
                        log = o.optString("log")
                    )
                )
            }
        }
        return list
    }

    fun addHistory(entry: HistoryEntry) {
        val list = history()
        list.add(0, entry)
        while (list.size > 200) list.removeAt(list.size - 1)
        val array = JSONArray()
        list.forEach {
            array.put(
                JSONObject().apply {
                    put("title", it.title)
                    put("uri", it.uri)
                    put("mime", it.mime)
                    put("when", it.whenText)
                    put("size", it.sizeText)
                    put("video", it.video)
                    put("detail", it.detail)
                    put("log", it.log)
                }
            )
        }
        sp.edit().putString("history", array.toString()).apply()
    }

    /**
     * Remove one saved row. History only ever loses an item because someone asked for
     * it: nothing here expires or is trimmed away behind his back.
     */
    fun removeHistory(entry: HistoryEntry) {
        val list = history()
        val at = list.indexOfFirst { it.uri == entry.uri && it.title == entry.title && it.whenText == entry.whenText }
        if (at < 0) return
        list.removeAt(at)
        val array = JSONArray()
        list.forEach {
            array.put(
                JSONObject().apply {
                    put("title", it.title)
                    put("uri", it.uri)
                    put("mime", it.mime)
                    put("when", it.whenText)
                    put("size", it.sizeText)
                    put("video", it.video)
                    put("detail", it.detail)
                    put("log", it.log)
                }
            )
        }
        sp.edit().putString("history", array.toString()).apply()
    }

    fun clearHistory() = sp.edit().putString("history", "[]").apply()
}

data class HistoryEntry(
    val title: String,
    val uri: String,
    val mime: String,
    val whenText: String,
    val sizeText: String,
    val video: Boolean,
    /** How it was fetched, and anything the run had to say. Kept so a download that
     *  came out wrong can be reported after the fact, not only a failed one. */
    val detail: String = "",
    val log: String = ""
)
