package com.treasury.aaverebalancer

import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.treasury.aaverebalancer.data.BackupManager
import com.treasury.aaverebalancer.databinding.ActivityConfigBinding
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader

class ConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityConfigBinding
    private lateinit var prefs: SharedPreferences
    private lateinit var backupManager: BackupManager

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { 
            lifecycleScope.launch {
                try {
                    val json = backupManager.createBackup()
                    contentResolver.openOutputStream(it)?.use { out ->
                        out.write(json.toByteArray())
                    }
                    Toast.makeText(this@ConfigActivity, "Backup exported successfully.", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this@ConfigActivity, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            lifecycleScope.launch {
                try {
                    val json = contentResolver.openInputStream(it)?.use { input ->
                        BufferedReader(InputStreamReader(input)).readText()
                    } ?: throw Exception("Could not read file")
                    
                    backupManager.restoreBackup(json)
                    loadConfigIntoUi() // Refresh UI with imported settings
                    Toast.makeText(this@ConfigActivity, "Backup restored successfully.", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this@ConfigActivity, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = SecurePrefs.get(this)
        backupManager = BackupManager(this)
        loadConfigIntoUi()

        binding.rgSigningMethod.setOnCheckedChangeListener { _, checkedId ->
            val isInternal = checkedId == R.id.rbInternal
            binding.llInternalPk.visibility = if (isInternal) View.VISIBLE else View.GONE
            binding.llExternalAddress.visibility = if (isInternal) View.GONE else View.VISIBLE
        }

        binding.btnExport.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Security Warning")
                .setMessage("The backup file will contain your Private Key and settings in plain text. Store it securely and delete it after use.\n\nContinue?")
                .setPositiveButton("Export") { _, _ ->
                    exportLauncher.launch("aave_rebalancer_backup.json")
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        binding.btnImport.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Restore Backup")
                .setMessage("Importing a backup will OVERWRITE your current settings and history. This cannot be undone.\n\nContinue?")
                .setPositiveButton("Import") { _, _ ->
                    importLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
                }
                .setNegativeButton("Cancel", null)
                .show()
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
