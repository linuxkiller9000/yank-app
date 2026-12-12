package com.linuxkiller9000.yank

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class HistoryAdapter(
    private val onOpen: (HistoryEntry) -> Unit,
    private val onLog: (HistoryEntry) -> Unit = {}
) :
    RecyclerView.Adapter<HistoryAdapter.Holder>() {

    private var items: List<HistoryEntry> = emptyList()

    fun submit(list: List<HistoryEntry>) {
        items = list
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.item_icon)
        val title: TextView = view.findViewById(R.id.item_title)
        val detail: TextView = view.findViewById(R.id.item_detail)
        val open: TextView = view.findViewById(R.id.item_open)
        val log: TextView = view.findViewById(R.id.item_log)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_history, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = items[position]
        holder.icon.setImageResource(
            if (entry.video) R.drawable.ic_film else R.drawable.ic_music
        )
        holder.title.text = entry.title
        holder.detail.text = listOf(entry.whenText, entry.sizeText)
            .filter { it.isNotBlank() }
            .joinToString("  ·  ")
        holder.open.setOnClickListener { onOpen(entry) }
        holder.log.setOnClickListener { onLog(entry) }
        holder.itemView.setOnClickListener { onOpen(entry) }
        // A finished download that came out wrong is the case where the evidence
        // matters most, so the log is reachable from a saved row, not only a failed one.
        holder.itemView.setOnLongClickListener {
            onLog(entry)
            true
        }
    }
}
