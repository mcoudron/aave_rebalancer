package com.treasury.aaverebalancer

import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.treasury.aaverebalancer.databinding.ActivityConfigBinding

class ConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityConfigBinding
    private lateinit var prefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = SecurePrefs.get(this)
        loadConfigIntoUi()

        binding.rgSigningMethod.setOnCheckedChangeListener { _, checkedId ->
            val isInternal = checkedId == R.id.rbInternal
            binding.llInternalPk.visibility = if (isInternal) View.VISIBLE else View.GONE
            binding.llExternalAddress.visibility = if (isInternal) View.GONE else View.VISIBLE
        }

        binding.btnSave.setOnClickListener {
            saveConfigFromUi()
            Toast.makeText(this, "Configuration saved.", Toast.LENGTH_SHORT).show()
            finish()
        }

        binding.btnCancel.setOnClickListener {
            finish()
        }
    }

    private fun loadConfigIntoUi() {
        binding.etRpc.setText(prefs.getString("RPC_URL", "https://polygon.drpc.org"))
        
        val signingMethod = prefs.getString("SIGNING_METHOD", "internal")
        if (signingMethod == "external") {
            binding.rbExternal.isChecked = true
            binding.llInternalPk.visibility = View.GONE
            binding.llExternalAddress.visibility = View.VISIBLE
        } else {
            binding.rbInternal.isChecked = true
            binding.llInternalPk.visibility = View.VISIBLE
            binding.llExternalAddress.visibility = View.GONE
        }

        binding.etPrivateKey.setText(prefs.getString("PRIVATE_KEY", ""))
        binding.etWalletAddress.setText(prefs.getString("WALLET_ADDRESS", ""))
        
        binding.etTargetLtv.setText(prefs.getString("TARGET_LTV", "0.10"))
        binding.etSellFraction.setText(prefs.getString("SELL_FRACTION", "0.10"))
        binding.etSlippage.setText(prefs.getString("SLIPPAGE_PCT", "1.0"))
        binding.etMinBorrow.setText(prefs.getString("MIN_BORROW_USDC", "10.0"))
        binding.etMinSell.setText(prefs.getString("MIN_SELL_WBTC", "0.00001"))
        binding.switchDryRun.isChecked = prefs.getBoolean("DRY_RUN", true)
    }

    private fun saveConfigFromUi() {
        val signingMethod = if (binding.rbInternal.isChecked) "internal" else "external"
        
        prefs.edit()
            .putString("RPC_URL", binding.etRpc.text.toString().trim())
            .putString("SIGNING_METHOD", signingMethod)
            .putString("PRIVATE_KEY", binding.etPrivateKey.text.toString().trim())
            .putString("WALLET_ADDRESS", binding.etWalletAddress.text.toString().trim())
            .putString("TARGET_LTV", binding.etTargetLtv.text.toString().trim())
            .putString("SELL_FRACTION", binding.etSellFraction.text.toString().trim())
            .putString("SLIPPAGE_PCT", binding.etSlippage.text.toString().trim())
            .putString("MIN_BORROW_USDC", binding.etMinBorrow.text.toString().trim())
            .putString("MIN_SELL_WBTC", binding.etMinSell.text.toString().trim())
            .putBoolean("DRY_RUN", binding.switchDryRun.isChecked)
            .apply()
    }
}
