package com.treasury.aaverebalancer.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [StateEntity::class, TradeEntity::class, SnapshotEntity::class], version = 1)
abstract class TreasuryDatabase : RoomDatabase() {
    abstract fun stateDao(): StateDao
    abstract fun tradeDao(): TradeDao
    abstract fun snapshotDao(): SnapshotDao

    companion object {
        @Volatile
        private var INSTANCE: TreasuryDatabase? = null

        fun getDatabase(context: Context): TreasuryDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    TreasuryDatabase::class.java,
                    "treasury_database"
                ).build()
                INSTANCE = instance
                instance
            }
        }
    }
}
