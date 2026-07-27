package com.treasury.aaverebalancer.data.db

import androidx.room.*

@Dao
interface StateDao {
    @Query("SELECT value FROM state WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Query("SELECT * FROM state")
    suspend fun getAll(): List<StateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun set(state: StateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setAll(states: List<StateEntity>)

    @Query("DELETE FROM state")
    suspend fun clear()
}

@Dao
interface TradeDao {
    @Insert
    suspend fun insert(trade: TradeEntity)

    @Insert
    suspend fun insertAll(trades: List<TradeEntity>)

    @Query("SELECT * FROM trades ORDER BY id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<TradeEntity>

    @Query("SELECT * FROM trades")
    suspend fun getAll(): List<TradeEntity>

    @Query("DELETE FROM trades")
    suspend fun clear()
}

@Dao
interface SnapshotDao {
    @Insert
    suspend fun insert(snapshot: SnapshotEntity)

    @Insert
    suspend fun insertAll(snapshots: List<SnapshotEntity>)

    @Query("SELECT * FROM snapshots ORDER BY id DESC LIMIT 1")
    suspend fun getLast(): SnapshotEntity?

    @Query("SELECT * FROM snapshots ORDER BY id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<SnapshotEntity>

    @Query("SELECT * FROM snapshots")
    suspend fun getAll(): List<SnapshotEntity>

    @Query("DELETE FROM snapshots")
    suspend fun clear()
}
