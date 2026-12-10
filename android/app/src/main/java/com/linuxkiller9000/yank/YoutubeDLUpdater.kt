package com.linuxkiller9000.yank

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL

/**
 * YouTube changes often enough that the bundled extractor goes stale. This is
 * the same update path the library itself documents, exposed from Settings.
 */
object YoutubeDLUpdater {

    fun update(context: Context): String {
        return try {
            val status = YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
            when (status) {
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Already up to date."
                YoutubeDL.UpdateStatus.DONE -> "Updated to the latest yt-dlp."
                else -> "Update finished."
            }
        } catch (t: Throwable) {
            "Could not update: ${t.message ?: "unknown error"}"
        }
    }
}
