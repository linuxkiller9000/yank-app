package com.linuxkiller9000.yank

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.app.Dialog
import android.graphics.Color
import android.view.Gravity
import android.view.WindowManager
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * The format sheet: what this link offers, as rows a person can read.
 *
 * One Suggested row first, then video rows by resolution, then audio rows. Each row
 * carries the resolution, the container and codec, the bitrate and the size, with a
 * leading "~" for an estimate and "?" for a size nobody knows yet. The old sheet was
 * one AlertDialog of concatenated strings, which is why it read as nonsense.
 */
object FormatSheet {

    fun show(
        activity: Activity,
        title: String,
        choices: List<Engine.Choice>,
        onPick: (Engine.Choice, Boolean) -> Unit
    ) {
        val sheet = Dialog(activity)
        // Subtitles are a per-download switch, off unless he turns it on, and they sit
        // here next to the format because whether he wants them depends on the video.
        var subtitlesOn = false
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), dp(activity, 20))
            setBackgroundColor(color(activity, R.color.card))
        }

        content.addView(heading(activity, title))
        content.addView(subheading(activity, "Choose what to save. Suggested is the best one that fits a phone."))
        if (choices.any { it.mode == Engine.Mode.VIDEO }) {
            content.addView(subtitleSwitch(activity) { on -> subtitlesOn = on })
        }

        val suggested = choices.firstOrNull { it.suggested }
        if (suggested != null) {
            content.addView(label(activity, "Suggested"))
            content.addView(row(activity, suggested, isSuggested = true) {
                sheet.dismiss()
                onPick(suggested, subtitlesOn)
            })
        }

        val videos = choices.filter { it.mode == Engine.Mode.VIDEO && it !== suggested }
        val audios = choices.filter { it.mode == Engine.Mode.AUDIO && it !== suggested }
        if (videos.isNotEmpty()) {
            content.addView(label(activity, "Video"))
            videos.forEach { choice -> content.addView(row(activity, choice, false) {
                sheet.dismiss()
                onPick(choice, subtitlesOn)
            }) }
        }
        if (audios.isNotEmpty()) {
            content.addView(label(activity, "Audio"))
            audios.forEach { choice -> content.addView(row(activity, choice, false) {
                sheet.dismiss()
                onPick(choice, subtitlesOn)
            }) }
        }

        content.addView(footer(activity, choices))

        val scroller = ScrollView(activity).apply {
            addView(content)
            setBackgroundColor(color(activity, R.color.card))
        }
        sheet.setContentView(scroller)
        sheet.window?.let { window ->
            // A sheet, not a centred dialog: it rises from the bottom and leaves the
            // top of the screen visible.
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            window.setGravity(Gravity.BOTTOM)
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setDimAmount(0.4f)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(color(activity, R.color.card)))
        }
        sheet.show()
    }

    /**
     * Where the file lands and how much room is left, before he commits to a size.
     * The folder is the one he picked; free space is the shared storage he will write
     * into, not the app's private scratch folder, so the number is the one that matters.
     */
    private fun footer(context: Context, choices: List<Engine.Choice>): TextView = TextView(context).apply {
        val prefs = Prefs(context)
        // Both destinations, because which one a file lands in is decided by the row
        // he taps here, not by a setting somewhere else.
        val hasVideo = choices.any { it.mode == Engine.Mode.VIDEO }
        val hasAudio = choices.any { it.mode == Engine.Mode.AUDIO }
        val folder = when {
            hasVideo && hasAudio -> prefs.videoFolder + " for video, " + prefs.audioFolder + " for audio"
            hasVideo -> prefs.videoFolder
            else -> prefs.audioFolder
        }
        val free = runCatching {
            val stat = android.os.StatFs(android.os.Environment.getExternalStorageDirectory().absolutePath)
            stat.availableBytes
        }.getOrNull()
        text = if (free != null) "Saves to $folder · ${Media.humanSize(free)} free" else "Saves to $folder"
        textSize = 11.5f
        setTextColor(color(context, R.color.text_secondary))
        setPadding(0, dp(context, 10), 0, 0)
    }

    private fun heading(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color(context, R.color.text_primary))
        setPadding(0, dp(context, 10), 0, dp(context, 2))
    }

    private fun subheading(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(color(context, R.color.text_secondary))
        setPadding(0, 0, 0, dp(context, 10))
    }

    private fun label(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text.uppercase()
        textSize = 11f
        letterSpacing = 0.08f
        setTextColor(color(context, R.color.text_secondary))
        setPadding(0, dp(context, 12), 0, dp(context, 6))
    }

    /**
     * The subtitle switch. Off when the sheet opens, every time: subtitles are a choice
     * about this download, never something that happens because a setting was left on.
     */
    private fun subtitleSwitch(context: Context, onChange: (Boolean) -> Unit): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 14).toFloat()
                setColor(color(context, R.color.field))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8) }
            val box = android.widget.CheckBox(context).apply {
                isChecked = false
                setOnCheckedChangeListener { _, checked -> onChange(checked) }
            }
            addView(box)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(context).apply {
                    text = "Subtitles"
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(color(context, R.color.text_primary))
                })
                addView(TextView(context).apply {
                    text = "Off. Turn on to save English subtitles beside the video."
                    textSize = 12f
                    setTextColor(color(context, R.color.text_secondary))
                    setPadding(0, dp(context, 2), 0, 0)
                })
            })
        }

    /** One format: the resolution or kind on the left, the facts and the size on the right. */
    private fun row(
        context: Context,
        choice: Engine.Choice,
        isSuggested: Boolean,
        onTap: () -> Unit
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
        background = GradientDrawable().apply {
            cornerRadius = dp(context, 14).toFloat()
            setColor(color(context, if (isSuggested) R.color.success_bg else R.color.field))
            if (isSuggested) setStroke(dp(context, 1), color(context, R.color.success))
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { onTap() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(context, 8) }

        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = choice.label
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(context, R.color.text_primary))
            })
            addView(TextView(context).apply {
                text = choice.detail
                textSize = 12f
                setTextColor(color(context, R.color.text_secondary))
                setPadding(0, dp(context, 2), 0, 0)
            })
        })

        addView(TextView(context).apply {
            text = sizeText(choice.sizeBytes)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(context, if (choice.sizeBytes == null) R.color.text_secondary else R.color.text_primary))
            gravity = Gravity.END
        })
    }

    /** Exact sizes bare, estimates with a leading ~, and "?" when nobody knows yet. */
    internal fun sizeText(bytes: Long?): String = when {
        bytes == null -> "?"
        bytes <= 0 -> "?"
        else -> "~" + Media.humanSize(bytes)
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun color(context: Context, id: Int): Int = ContextCompat.getColor(context, id)
}
