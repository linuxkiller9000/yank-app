package com.linuxkiller9000.yank

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

class QueueAdapter : RecyclerView.Adapter<QueueAdapter.Holder>() {

    private var items: List<Engine.Item> = emptyList()

    var onClick: ((Engine.Item) -> Unit)? = null
    var onFix: ((Engine.Item) -> Unit)? = null

    fun submit(list: List<Engine.Item>) {
        items = list
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.item_icon)
        val title: TextView = view.findViewById(R.id.item_title)
        val detail: TextView = view.findViewById(R.id.item_detail)
        val badge: TextView = view.findViewById(R.id.item_badge)
        val action: TextView = view.findViewById(R.id.item_action)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_download, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.itemView.setOnClickListener { onClick?.invoke(item) }
        val context = holder.itemView.context
        holder.icon.setImageResource(
            if (item.mode == Engine.Mode.VIDEO) R.drawable.ic_film else R.drawable.ic_music
        )
        holder.title.text = item.title
        holder.detail.text = item.detail
        when (item.status) {
            Engine.Status.QUEUED -> {
                holder.badge.setText(R.string.nav_queue)
                holder.badge.setBackgroundResource(R.drawable.bg_pill_neutral)
                holder.badge.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
            Engine.Status.WORKING -> {
                holder.badge.text = "Working"
                holder.badge.setBackgroundResource(R.drawable.bg_pill_accent)
                holder.badge.setTextColor(ContextCompat.getColor(context, R.color.accent))
            }
            Engine.Status.SAVED -> {
                holder.badge.text = "Saved"
                holder.badge.setBackgroundResource(R.drawable.bg_pill_success)
                holder.badge.setTextColor(ContextCompat.getColor(context, R.color.success))
            }
            Engine.Status.FAILED -> {
                holder.badge.text = "Failed"
                holder.badge.setBackgroundResource(R.drawable.bg_pill_warning)
                holder.badge.setTextColor(ContextCompat.getColor(context, R.color.warning))
            }
        }
        val label = when (item.fix) {
            Sites.Fix.SIGN_IN -> "Sign in"
            Sites.Fix.UPDATE_ENGINE -> "Update engine"
            Sites.Fix.RETRY -> "Retry"
            Sites.Fix.NONE -> ""
        }
        holder.action.text = label
        holder.action.visibility = if (label.isEmpty()) View.GONE else View.VISIBLE
        holder.action.setOnClickListener { onFix?.invoke(item) }
    }
}
