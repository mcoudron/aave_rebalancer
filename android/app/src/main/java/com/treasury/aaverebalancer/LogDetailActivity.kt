package com.treasury.aaverebalancer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.treasury.aaverebalancer.databinding.ActivityLogDetailBinding
import com.treasury.aaverebalancer.domain.LogEntry

class LogDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLogDetailBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val logEntry = if (android.os.Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra("LOG_ENTRY", LogEntry::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<LogEntry>("LOG_ENTRY")
        } ?: run {
            finish()
            return
        }

        binding.tvDetailTime.text = logEntry.timestamp.replace("T", " ").take(19)
        binding.tvDetailMessage.text = logEntry.message
        
        if (logEntry.details != null) {
            binding.tvDetailExtra.visibility = View.VISIBLE
            binding.tvDetailExtra.text = "Additional Info:\n${logEntry.details}"
        } else {
            binding.tvDetailExtra.visibility = View.GONE
        }

        if (logEntry.txHash != null) {
            binding.btnViewExplorer.visibility = View.VISIBLE
            binding.btnViewExplorer.setOnClickListener {
                val url = "https://polygonscan.com/tx/${logEntry.txHash}"
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
        } else {
            binding.btnViewExplorer.visibility = View.GONE
        }

        binding.btnBack.setOnClickListener {
            finish()
        }
    }
}
