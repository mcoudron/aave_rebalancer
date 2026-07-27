package com.treasury.aaverebalancer

import android.content.Context
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.treasury.aaverebalancer.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: android.content.SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Start the embedded Python runtime (Chaquopy)
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }

        prefs = getSharedPreferences("treasury_config", Context.MODE_PRIVATE)
        loadConfigIntoUi()

        binding.logView.movementMethod = ScrollingMovementMethod()

        binding.btnSave.setOnClickListener { saveConfigFromUi(); appendLog("✔ Configuration saved.") }
        binding.btnRefresh.setOnClickListener { onRefreshStatus() }
        binding.btnRunOnce.setOnClickListener { onRunOnce() }
        binding.btnResetBase.setOnClickListener { onResetBase() }

        appendLog("App ready. Python ${Python.isStarted()}. Configure your values, Save, then Refresh Status.")
    }

    // ── Config <-> UI ─────────────────────────────────────────────────────────

    private fun loadConfigIntoUi() {
        binding.etRpc.setText(prefs.getString("RPC_URL", "https://polygon-rpc.com"))
        binding.etPrivateKey.setText(prefs.getString("PRIVATE_KEY", ""))
        binding.etTargetLtv.setText(prefs.getString("TARGET_LTV", "0.10"))
        binding.etSellFraction.setText(prefs.getString("SELL_FRACTION", "0.10"))
        binding.etSlippage.setText(prefs.getString("SLIPPAGE_PCT", "1.0"))
        binding.etMinBorrow.setText(prefs.getString("MIN_BORROW_USDC", "10.0"))
        binding.etMinSell.setText(prefs.getString("MIN_SELL_WBTC", "0.00001"))
        binding.switchDryRun.isChecked = prefs.getBoolean("DRY_RUN", true)
    }

    private fun saveConfigFromUi() {
        prefs.edit()
            .putString("RPC_URL", binding.etRpc.text.toString().trim())
            .putString("PRIVATE_KEY", binding.etPrivateKey.text.toString().trim())
            .putString("TARGET_LTV", binding.etTargetLtv.text.toString().trim())
            .putString("SELL_FRACTION", binding.etSellFraction.text.toString().trim())
            .putString("SLIPPAGE_PCT", binding.etSlippage.text.toString().trim())
            .putString("MIN_BORROW_USDC", binding.etMinBorrow.text.toString().trim())
            .putString("MIN_SELL_WBTC", binding.etMinSell.text.toString().trim())
            .putBoolean("DRY_RUN", binding.switchDryRun.isChecked)
            .apply()
    }

    /** Build the config JSON handed to bridge.py. DB lives in app-private storage. */
    private fun buildConfigJson(): String {
        saveConfigFromUi()
        val dbPath = File(filesDir, "treasury.db").absolutePath
        val json = JSONObject()
        json.put("RPC_URL", prefs.getString("RPC_URL", "https://polygon-rpc.com"))
        json.put("PRIVATE_KEY", prefs.getString("PRIVATE_KEY", ""))
        json.put("TARGET_LTV", prefs.getString("TARGET_LTV", "0.10"))
        json.put("SELL_FRACTION", prefs.getString("SELL_FRACTION", "0.10"))
        json.put("SLIPPAGE_PCT", prefs.getString("SLIPPAGE_PCT", "1.0"))
        json.put("MIN_BORROW_USDC", prefs.getString("MIN_BORROW_USDC", "10.0"))
        json.put("MIN_SELL_WBTC", prefs.getString("MIN_SELL_WBTC", "0.00001"))
        json.put("DRY_RUN", if (prefs.getBoolean("DRY_RUN", true)) "true" else "false")
        json.put("DB_PATH", dbPath)
        json.put("CHECK_INTERVAL_S", "86400")
        return json.toString()
    }

    private fun bridge(): PyObject =
        Python.getInstance().getModule("bridge")

    // ── Actions ────────────────────────────────────────────────────────────────

    private fun onRefreshStatus() {
        val cfg = buildConfigJson()
        setBusy(true, "Fetching status…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                bridge().callAttr("get_status", cfg).toString()
            }
            renderStatus(result)
            setBusy(false)
        }
    }

    private fun onRunOnce() {
        val cfg = buildConfigJson()
        val mode = if (binding.switchDryRun.isChecked) "DRY-RUN" else "LIVE"
        setBusy(true, "Running one cycle ($mode)…")
        appendLog("\n──────── Run cycle ($mode) @ ${now()} ────────")
        lifecycleScope.launch {
            val out = withContext(Dispatchers.IO) {
                bridge().callAttr("run_once", cfg).toString()
            }
            appendLog(out)
            setBusy(false)
            onRefreshStatus()
        }
    }

    private fun onResetBase() {
        val cfg = buildConfigJson()
        setBusy(true, "Resetting BASE from on-chain balance…")
        appendLog("\n──────── Reset BASE @ ${now()} ────────")
        lifecycleScope.launch {
            val out = withContext(Dispatchers.IO) {
                bridge().callAttr("reset_base", cfg).toString()
            }
            appendLog(out)
            setBusy(false)
            onRefreshStatus()
        }
    }

    // ── Rendering ────────────────────────────────────────────────────────────────

    private fun renderStatus(jsonStr: String) {
        try {
            val o = JSONObject(jsonStr)
            if (!o.optBoolean("ok", false)) {
                binding.statusCard.text = "Status error:\n${o.optString("error", "unknown")}"
                return
            }
            val ltv = o.optDouble("ltv", 0.0) * 100
            val target = o.optDouble("target_ltv", 0.0) * 100
            val sb = StringBuilder()
            sb.append("Wallet: ").append(shorten(o.optString("wallet"))).append('\n')
            sb.append("Mode: ").append(if (o.optBoolean("dry_run")) "DRY-RUN" else "LIVE").append('\n')
            sb.append("wBTC collateral: ").append(fmt(o.optDouble("wbtc_collateral"), 8)).append(" BTC\n")
            sb.append("BASE (floor): ").append(fmt(o.optDouble("base_wbtc"), 8)).append(" BTC\n")
            sb.append("Surplus: ").append(fmt(o.optDouble("surplus_wbtc"), 8)).append(" BTC\n")
            sb.append("Collateral: $").append(fmt(o.optDouble("collateral_usd"), 2)).append('\n')
            sb.append("Debt: $").append(fmt(o.optDouble("debt_usd"), 2)).append('\n')
            sb.append("LTV: ").append(fmt(ltv, 2)).append("%  (target ≤ ").append(fmt(target, 2)).append("%)\n")
            sb.append("Health factor: ").append(fmt(o.optDouble("health_factor"), 4)).append('\n')
            sb.append("wBTC price: $").append(fmt(o.optDouble("wbtc_price_usd"), 2)).append('\n')
            sb.append("Avg cost: $").append(fmt(o.optDouble("avg_cost_usd"), 2)).append('\n')
            sb.append("In profit: ").append(if (o.optBoolean("in_profit")) "YES ✅" else "no")
            binding.statusCard.text = sb.toString()
        } catch (e: Exception) {
            binding.statusCard.text = "Could not parse status:\n$jsonStr"
        }
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private fun setBusy(busy: Boolean, msg: String? = null) {
        binding.progress.visibility = if (busy) android.view.View.VISIBLE else android.view.View.GONE
        binding.btnRunOnce.isEnabled = !busy
        binding.btnResetBase.isEnabled = !busy
        binding.btnRefresh.isEnabled = !busy
        if (msg != null) appendLog(msg)
    }

    private fun appendLog(text: String) {
        binding.logView.append(text + "\n")
        // Auto-scroll to bottom
        binding.logScroll.post { binding.logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
    }

    private fun fmt(v: Double, decimals: Int): String =
        String.format(Locale.US, "%,.${decimals}f", v)

    private fun shorten(addr: String): String =
        if (addr.length > 12) "${addr.take(6)}…${addr.takeLast(4)}" else addr

    private fun now(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
}
