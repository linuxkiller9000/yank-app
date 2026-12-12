package com.linuxkiller9000.yank

import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * The Activity list: one row for every download in this session, all of them, always.
 *
 * This used to be a RecyclerView sitting inside the page's ScrollView, and that is what
 * produced "5 ITEMS" above a single visible row: a wrapping list inside a scrolling parent
 * measures itself once, keeps that height, and quietly clips everything after it. A plain
 * vertical container grows with its rows and cannot do that. The list still clears when the
 * app closes, because the session lives in memory only; History is the part that persists.
 */
object QueueRows {

    fun render(
        container: LinearLayout,
        items: List<Engine.Item>,
        onClick: (Engine.Item) -> Unit,
        onFix: (Engine.Item) -> Unit,
        onStop: (Engine.Item) -> Unit = {}
    ) {
        container.removeAllViews()
        items.forEach { item ->
            val row = LayoutInflater.from(container.context)
                .inflate(R.layout.item_download, container, false)
            bind(row, item, onClick, onFix, onStop)
            container.addView(row)
        }
    }

    /** One row: icon, title, the latest thing it said, a state pill and its own next step. */
    fun bind(
        view: View,
        item: Engine.Item,
        onClick: (Engine.Item) -> Unit,
        onFix: (Engine.Item) -> Unit,
        onStop: (Engine.Item) -> Unit = {}
    ) {
        val icon: ImageView = view.findViewById(R.id.item_icon)
        val title: TextView = view.findViewById(R.id.item_title)
        val detail: TextView = view.findViewById(R.id.item_detail)
        val badge: TextView = view.findViewById(R.id.item_badge)
        val action: TextView = view.findViewById(R.id.item_action)
        val context = view.context

        view.setOnClickListener { onClick(item) }
        icon.setImageResource(if (item.mode == Engine.Mode.VIDEO) R.drawable.ic_film else R.drawable.ic_music)
        title.text = item.title
        detail.text = item.detail
        when (item.status) {
            Engine.Status.QUEUED -> {
                badge.setText(R.string.nav_queue)
                badge.setBackgroundResource(R.drawable.bg_pill_neutral)
                badge.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
            Engine.Status.WORKING -> {
                badge.text = "Working"
                badge.setBackgroundResource(R.drawable.bg_pill_accent)
                badge.setTextColor(ContextCompat.getColor(context, R.color.accent))
            }
            Engine.Status.SAVED -> {
                badge.text = "Saved"
                badge.setBackgroundResource(R.drawable.bg_pill_success)
                badge.setTextColor(ContextCompat.getColor(context, R.color.success))
            }
            Engine.Status.FAILED -> {
                badge.text = "Failed"
                badge.setBackgroundResource(R.drawable.bg_pill_warning)
                badge.setTextColor(ContextCompat.getColor(context, R.color.warning))
            }
        }
        // A stop belongs to him: waiting or running rows carry their own Stop control, so
        // one download can be stopped without stopping the rest or opening anything else.
        val stoppable = item.status == Engine.Status.QUEUED || item.status == Engine.Status.WORKING
        val label = when {
            stoppable -> "Stop"
            item.fix == Sites.Fix.SIGN_IN -> "Sign in"
            item.fix == Sites.Fix.UPDATE_ENGINE -> "Update engine"
            item.fix == Sites.Fix.RETRY -> "Retry"
            else -> ""
        }
        action.text = label
        action.visibility = if (label.isEmpty()) View.GONE else View.VISIBLE
        action.setOnClickListener { if (stoppable) onStop(item) else onFix(item) }
    }
}
