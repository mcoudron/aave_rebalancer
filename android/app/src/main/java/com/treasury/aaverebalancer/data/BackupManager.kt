package com.treasury.aaverebalancer.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.treasury.aaverebalancer.SecurePrefs
import com.treasury.aaverebalancer.data.db.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BackupManager(private val context: Context) {

    private val gson = Gson()
    private val db = TreasuryDatabase.getDatabase(context)
    private val prefs = SecurePrefs.get(context)

    suspend fun createBackup(): String = withContext(Dispatchers.IO) {
        val settings = prefs.all
        val state = db.stateDao().getAll()
        val trades = db.tradeDao().getAll()
        val snapshots = db.snapshotDao().getAll()

        val backup = BackupData(settings, state, trades, snapshots)
        gson.toJson(backup)
    }

    suspend fun restoreBackup(json: String) = withContext(Dispatchers.IO) {
        val type = object : TypeToken<BackupData>() {}.type
        val backup: BackupData = gson.fromJson(json, type)

        // 1. Restore SharedPreferences
        val editor = prefs.edit()
        editor.clear()
        for ((key, value) in backup.settings) {
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Number -> {
                    // Gson often parses numbers as Doubles
                    val d = value.toDouble()
                    if (d == d.toInt().toDouble()) {
                        editor.putInt(key, d.toInt())
                    } else if (d == d.toLong().toDouble()) {
                        editor.putLong(key, d.toLong())
                    } else {
                        editor.putFloat(key, d.toFloat())
                    }
                }
            }
        }
        editor.apply()

        // 2. Restore Database
        db.stateDao().clear()
        db.tradeDao().clear()
        db.snapshotDao().clear()

        db.stateDao().setAll(backup.state)
        db.tradeDao().insertAll(backup.trades)
        db.snapshotDao().insertAll(backup.snapshots)
    }
}
