package com.offline.videomerger

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class QueueAdapter(
    private val items: MutableList<VideoItem>,
    private val onPlay: (VideoItem) -> Unit,
    private val onMove: (Int, Int) -> Unit,
    private val onRemove: (Int) -> Unit
) : RecyclerView.Adapter<QueueAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val tvIndex: TextView = view.findViewById(R.id.tvIndex)
        val tvName: TextView = view.findViewById(R.id.tvName)
        val tvMeta: TextView = view.findViewById(R.id.tvMeta)
        val btnPlay: Button = view.findViewById(R.id.btnPlay)
        val btnUp: Button = view.findViewById(R.id.btnUp)
        val btnDown: Button = view.findViewById(R.id.btnDown)
        val btnRemove: Button = view.findViewById(R.id.btnRemove)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvIndex.text = "${position + 1}"
        holder.tvName.text = item.name
        holder.tvMeta.text =
            "${FormatUtils.formatDuration(item.durationSec)} • ${item.resolution} • ${FormatUtils.formatSize(item.sizeBytes)}"

        holder.btnUp.isEnabled = position > 0
        holder.btnDown.isEnabled = position < items.lastIndex

        holder.btnPlay.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos in items.indices) onPlay(items[pos])
        }
        holder.btnUp.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos > 0) onMove(pos, pos - 1)
        }
        holder.btnDown.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos in 0 until items.lastIndex) onMove(pos, pos + 1)
        }
        holder.btnRemove.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos in items.indices) onRemove(pos)
        }
    }
}
