package com.treasury.aaverebalancer

import com.treasury.aaverebalancer.blockchain.SignatureRequestException
import android.net.Uri
import android.content.Intent
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.treasury.aaverebalancer.blockchain.Web3Service
import com.treasury.aaverebalancer.data.api.ParaswapClient
import com.treasury.aaverebalancer.data.db.TreasuryDatabase
import com.treasury.aaverebalancer.databinding.ActivityMainBinding
import com.treasury.aaverebalancer.domain.RebalancerStrategy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.treasury.aaverebalancer.domain.LogEntry
import androidx.recyclerview.widget.LinearLayoutManager
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: android.content.SharedPreferences
    private val logAdapter = LogAdapter { entry ->
        val intent = Intent(this, LogDetailActivity::class.java)
        intent.putExtra("LOG_ENTRY", entry)
        startActivity(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = SecurePrefs.get(this)

        binding.rvLogs.layoutManager = LinearLayoutManager(this)
        binding.rvLogs.adapter = logAdapter

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, ConfigActivity::class.java))
        }
        binding.btnHistory.setOnClickListener {
            startActivity(Intent(this, HistoryActivity::class.java))
        }
        binding.btnRefresh.setOnClickListener { onRefreshStatus() }
        binding.btnRunOnce.setOnClickListener { onRunOnce() }
        binding.btnResetBase.setOnClickListener { onResetBase() }

        appendLog(LogEntry(now(), "INFO", "App ready (Native Kotlin). Tap Refresh Status or Settings."))
    }

    override fun onStart() {
        super.onStart()
        onRefreshStatus()
    }

    private fun getStrategy(): RebalancerStrategy {
        val rpc = prefs.getString("RPC_URL", "https://polygon.drpc.org")!!
        val pk = prefs.getString("PRIVATE_KEY", "")!!
        val signingMethod = prefs.getString("SIGNING_METHOD", "internal") ?: "internal"
        val manualAddress = prefs.getString("WALLET_ADDRESS", "") ?: ""
        
        val web3 = Web3Service(
            rpcUrl = rpc,
            privateKey = if (pk.isNotBlank()) pk else null,
            signingMethod = signingMethod,
            manualAddress = if (manualAddress.isNotBlank()) manualAddress else null
        )
        
        val config = RebalancerStrategy.Config(
            targetLtv = prefs.getString("TARGET_LTV", "0.10")!!.toDouble(),
            sellFraction = prefs.getString("SELL_FRACTION", "0.10")!!.toDouble(),
            slippagePct = prefs.getString("SLIPPAGE_PCT", "1.0")!!.toDouble(),
            minBorrowUsdc = prefs.getString("MIN_BORROW_USDC", "10.0")!!.toDouble(),
            minSellWbtc = prefs.getString("MIN_SELL_WBTC", "0.00001")!!.toDouble(),
            dryRun = prefs.getBoolean("DRY_RUN", true)
        )

        return RebalancerStrategy(
            web3,
            ParaswapClient.instance,
            TreasuryDatabase.getDatabase(this),
            config
        )
    }

    private fun onRefreshStatus() {
        setBusy(true, "Fetching status…")
        lifecycleScope.launch {
            try {
                val strategy = getStrategy()
                val status = strategy.getStatus()
                renderStatus(status)
                // If it's the first load or an explicit refresh, we might want to log it
                // but getStatus() doesn't return LogEntry objects. 
                // For now, let's just log success if it's okay.
                if (status["ok"] == true) {
                    appendLog(LogEntry(now(), "INFO", "Status refreshed successfully."))
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Unknown error"
                when {
                    msg.contains("429") || msg.contains("Rate limit") ->
                        appendLog(LogEntry(now(), "ERROR", "Error: Rate Limited. Switch RPC in Settings (try polygon.drpc.org or 1rpc.io)."))
                    msg.contains("401") || msg.contains("API key disabled") -> 
                        appendLog(LogEntry(now(), "ERROR", "Error: RPC Key Disabled. Try a different RPC URL."))
                    msg.contains("Index: 0") || msg.contains("Index 0 out of bounds") ->
                        appendLog(LogEntry(now(), "ERROR", "Error: Empty response from RPC. Contract call failed or wrong network."))
                    else -> appendLog(LogEntry(now(), "ERROR", "Error: $msg"))
                }
            }
            setBusy(false)
        }
    }

    private fun onRunOnce() {
        val dryRun = prefs.getBoolean("DRY_RUN", true)
        val mode = if (dryRun) "DRY-RUN" else "LIVE"
        setBusy(true, "Running one cycle ($mode)…")
        appendLog(LogEntry(now(), "INFO", "──────── Starting Run cycle ($mode) ────────"))
        lifecycleScope.launch {
            try {
                val strategy = getStrategy()
                val entries = strategy.runCycle()
                logAdapter.addEntries(entries)
                binding.rvLogs.post { binding.rvLogs.smoothScrollToPosition(logAdapter.itemCount - 1) }
            } catch (e: SignatureRequestException) {
                appendLog(LogEntry(now(), "INFO", "Switching to wallet to sign: ${e.description}"))
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(e.uri))
                startActivity(intent)
            } catch (e: Exception) {
                val msg = e.message ?: "Unknown error"
                when {
                    msg.contains("429") || msg.contains("Rate limit") ->
                        appendLog(LogEntry(now(), "ERROR", "Cycle failed: Rate Limited. Try again in a minute or switch RPC."))
                    msg.contains("Index: 0") ->
                        appendLog(LogEntry(now(), "ERROR", "Cycle failed: Empty RPC response. Check your RPC URL and network."))
                    else -> appendLog(LogEntry(now(), "ERROR", "Cycle failed: $msg"))
                }
            }
            setBusy(false)
            onRefreshStatus()
        }
    }

    private fun onResetBase() {
        setBusy(true, "Resetting BASE from on-chain balance…")
        appendLog(LogEntry(now(), "INFO", "──────── Starting Reset BASE ────────"))
        lifecycleScope.launch {
            try {
                val strategy = getStrategy()
                strategy.bootstrap()
                val entries = strategy.runCycle()
                logAdapter.addEntries(entries)
                binding.rvLogs.post { binding.rvLogs.smoothScrollToPosition(logAdapter.itemCount - 1) }
            } catch (e: SignatureRequestException) {
                appendLog(LogEntry(now(), "INFO", "Switching to wallet to sign: ${e.description}"))
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(e.uri))
                startActivity(intent)
            } catch (e: Exception) {
                appendLog(LogEntry(now(), "ERROR", "Reset failed: ${e.message}"))
            }
            setBusy(false)
            onRefreshStatus()
        }
    }

    private fun renderStatus(o: Map<String, Any>) {
        if (o["ok"] == false) {
            binding.statusCard.text = "Status error:\n${o["error"]}"
            return
        }
        val ltv = (o["ltv"] as Double) * 100
        val target = (prefs.getString("TARGET_LTV", "0.10")!!.toDouble()) * 100
        val sb = StringBuilder()
        sb.append("Wallet: ").append(shorten(o["wallet"] as String)).append('\n')
        sb.append("Mode: ").append(if (o["dry_run"] as Boolean) "DRY-RUN" else "LIVE").append('\n')
        sb.append("wBTC collateral: ").append(fmt(o["wbtc_collateral"] as Double, 8)).append(" BTC\n")
        sb.append("BASE (floor): ").append(fmt(o["base_wbtc"] as Double, 8)).append(" BTC\n")
        sb.append("Surplus: ").append(fmt(o["surplus_wbtc"] as Double, 8)).append(" BTC\n")
        sb.append("Collateral: $").append(fmt(o["collateral_usd"] as Double, 2)).append('\n')
        sb.append("Debt: $").append(fmt(o["debt_usd"] as Double, 2)).append('\n')
        sb.append("LTV: ").append(fmt(ltv, 2)).append("%  (target ≤ ").append(fmt(target, 2)).append("%)\n")
        sb.append("Health factor: ").append(fmt(o["health_factor"] as Double, 4)).append('\n')
        sb.append("wBTC price: $").append(fmt(o["wbtc_price_usd"] as Double, 2)).append('\n')
        sb.append("Avg cost: $").append(fmt(o["avg_cost_usd"] as Double, 2)).append('\n')
        sb.append("In profit: ").append(if (o["in_profit"] as Boolean) "YES ✅" else "no")
        binding.statusCard.text = sb.toString()
    }

    private fun setBusy(busy: Boolean, msg: String? = null) {
        binding.progress.visibility = if (busy) View.VISIBLE else View.GONE
        binding.btnRunOnce.isEnabled = !busy
        binding.btnResetBase.isEnabled = !busy
        binding.btnRefresh.isEnabled = !busy
        if (msg != null) appendLog(LogEntry(now(), "INFO", msg))
    }

    private fun appendLog(entry: LogEntry) {
        logAdapter.addEntry(entry)
        binding.rvLogs.post { binding.rvLogs.smoothScrollToPosition(logAdapter.itemCount - 1) }
    }

    private fun fmt(v: Double, decimals: Int): String =
        String.format(Locale.US, "%,.${decimals}f", v)

    private fun shorten(addr: String): String =
        if (addr.length > 12) "${addr.take(6)}…${addr.takeLast(4)}" else addr

    private fun now(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
}
