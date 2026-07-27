package com.treasury.aaverebalancer

import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.treasury.aaverebalancer.data.db.TreasuryDatabase
import com.treasury.aaverebalancer.databinding.ActivityHistoryBinding
import kotlinx.coroutines.launch

class HistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHistoryBinding
    private val adapter = HistoryAdapter { item ->
        val intent = Intent(this, HistoryDetailActivity::class.java)
        intent.putExtra("HISTORY_ITEM", item as Parcelable)
        startActivity(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.rvHistory.layoutManager = LinearLayoutManager(this)
        binding.rvHistory.adapter = adapter

        binding.btnClose.setOnClickListener { finish() }

        loadHistory()
    }

    private fun loadHistory() {
        lifecycleScope.launch {
            val db = TreasuryDatabase.getDatabase(this@HistoryActivity)
            val trades = db.tradeDao().getRecent(50)
            val snapshots = db.snapshotDao().getRecent(50)
            
            adapter.setData(trades, snapshots)
        }
    }
}
