package com.treasury.aaverebalancer

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.treasury.aaverebalancer.databinding.ItemLogBinding
import com.treasury.aaverebalancer.domain.LogEntry

class LogAdapter(private val onItemClick: (LogEntry) -> Unit) : RecyclerView.Adapter<LogAdapter.ViewHolder>() {

    private val items = mutableListOf<LogEntry>()

    fun addEntry(entry: LogEntry) {
        items.add(entry)
        notifyItemInserted(items.size - 1)
    }

    fun addEntries(newEntries: List<LogEntry>) {
        val start = items.size
        items.addAll(newEntries)
        notifyItemRangeInserted(start, newEntries.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = items[position]
        holder.bind(entry)
        holder.itemView.setOnClickListener { onItemClick(entry) }
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(private val binding: ItemLogBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(entry: LogEntry) {
            val time = if (entry.timestamp.contains("T")) {
                entry.timestamp.substringAfter("T").take(8)
            } else {
                entry.timestamp.substringAfter(" ").take(8)
            }
            binding.tvLogTime.text = time
            binding.tvLogMessage.text = entry.message
        }
    }
}
