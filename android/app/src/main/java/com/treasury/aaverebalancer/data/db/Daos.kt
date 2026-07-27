package com.treasury.aaverebalancer.data.db

import androidx.room.*

@Dao
interface StateDao {
    @Query("SELECT value FROM state WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun set(state: StateEntity)
}

@Dao
interface TradeDao {
    @Insert
    suspend fun insert(trade: TradeEntity)

    @Query("SELECT * FROM trades ORDER BY id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<TradeEntity>
}

@Dao
interface SnapshotDao {
    @Insert
    suspend fun insert(snapshot: SnapshotEntity)

    @Query("SELECT * FROM snapshots ORDER BY id DESC LIMIT 1")
    suspend fun getLast(): SnapshotEntity?

    @Query("SELECT * FROM snapshots ORDER BY id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<SnapshotEntity>
}
