package com.treasury.aaverebalancer

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.treasury.aaverebalancer.data.db.SnapshotEntity
import com.treasury.aaverebalancer.data.db.TradeEntity
import com.treasury.aaverebalancer.databinding.ItemHistoryBinding
import java.util.*

class HistoryAdapter(private val onItemClick: (Any) -> Unit) : RecyclerView.Adapter<HistoryAdapter.ViewHolder>() {

    private var items = mutableListOf<Any>()

    fun setData(trades: List<TradeEntity>, snapshots: List<SnapshotEntity>) {
        items.clear()
        items.addAll(trades)
        items.addAll(snapshots)
        // Sort by timestamp if possible, but for now just show them
        // Assuming ts is ISO string, we can sort it
        items.sortWith(compareByDescending { 
            when (it) {
                is TradeEntity -> it.ts
                is SnapshotEntity -> it.ts
                else -> ""
            }
        })
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.bind(item)
        holder.itemView.setOnClickListener { onItemClick(item) }
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(private val binding: ItemHistoryBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: Any) {
            when (item) {
                is TradeEntity -> {
                    binding.tvType.text = if (item.dryRun) "DRY-RUN TRADE" else "LIVE TRADE"
                    binding.tvDate.text = item.ts.replace("T", " ").take(19)
                    binding.tvDescription.text = "${item.action.uppercase(Locale.US)} ${item.amountIn} ${item.tokenIn} -> ${item.amountOut} ${item.tokenOut}"
                    binding.tvDetails.text = "Tx: ${if (item.txHash == "dry-run") "none" else item.txHash.take(12) + "..."}"
                }
                is SnapshotEntity -> {
                    binding.tvType.text = "SNAPSHOT"
                    binding.tvDate.text = item.ts.replace("T", " ").take(19)
                    binding.tvDescription.text = "LTV: ${String.format("%.2f", item.ltv * 100)}% | HF: ${String.format("%.3f", item.healthFactor)}"
                    binding.tvDetails.text = "WBTC: ${item.wbtcCollateral} | Debt: $${String.format("%.2f", item.usdcDebt)}"
                }
            }
        }
    }
}
