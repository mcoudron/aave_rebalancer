package com.treasury.aaverebalancer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.treasury.aaverebalancer.data.db.SnapshotEntity
import com.treasury.aaverebalancer.data.db.TradeEntity
import com.treasury.aaverebalancer.databinding.ActivityHistoryDetailBinding
import java.util.*

class HistoryDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHistoryDetailBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHistoryDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val item = if (android.os.Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra("HISTORY_ITEM", android.os.Parcelable::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<android.os.Parcelable>("HISTORY_ITEM")
        } ?: run {
            finish()
            return
        }

        binding.btnBack.setOnClickListener { finish() }

        renderDetails(item)
    }

    private fun renderDetails(item: Any) {
        val sb = StringBuilder()
        when (item) {
            is TradeEntity -> {
                binding.tvDetailTitle.text = "Trade Detail"
                sb.append("Action: ").append(item.action.uppercase(Locale.US)).append("\n")
                sb.append("Timestamp: ").append(item.ts.replace("T", " ")).append("\n")
                sb.append("Input: ").append(item.amountIn).append(" ").append(item.tokenIn).append("\n")
                sb.append("Output: ").append(item.amountOut).append(" ").append(item.tokenOut).append("\n")
                sb.append("Price: $").append(String.format("%.2f", item.priceUsd)).append("\n")
                sb.append("Dry Run: ").append(item.dryRun).append("\n")
                sb.append("\nTransaction Hash:\n").append(item.txHash)

                if (!item.dryRun && item.txHash != "dry-run" && item.txHash.startsWith("0x")) {
                    binding.btnViewOnExplorer.visibility = View.VISIBLE
                    binding.btnViewOnExplorer.setOnClickListener {
                        val url = "https://polygonscan.com/tx/${item.txHash}"
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                }
            }
            is SnapshotEntity -> {
                binding.tvDetailTitle.text = "Snapshot Detail"
                sb.append("Timestamp: ").append(item.ts.replace("T", " ")).append("\n")
                sb.append("LTV: ").append(String.format("%.2f%%", item.ltv * 100)).append("\n")
                sb.append("Health Factor: ").append(String.format("%.4f", item.healthFactor)).append("\n")
                sb.append("WBTC Collateral: ").append(item.wbtcCollateral).append(" BTC\n")
                sb.append("USDC Debt: $").append(String.format("%.2f", item.usdcDebt)).append("\n")
                sb.append("WBTC Price: $").append(String.format("%.2f", item.wbtcPriceUsd)).append("\n")
                sb.append("Avg Cost: $").append(String.format("%.2f", item.avgCostUsd)).append("\n")
                sb.append("BASE Floor: ").append(item.baseWbtc).append(" BTC")
            }
        }
        binding.tvDetailContent.text = sb.toString()
    }
}
