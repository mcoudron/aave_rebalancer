package com.treasury.aaverebalancer.data.db

import android.os.Parcelable
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.parcelize.Parcelize

@Entity(tableName = "state")
data class StateEntity(
    @PrimaryKey val key: String,
    val value: String
)

@Parcelize
@Entity(tableName = "trades")
data class TradeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: String,
    val action: String,
    val tokenIn: String,
    val amountIn: Double,
    val tokenOut: String,
    val amountOut: Double,
    val priceUsd: Double,
    val txHash: String,
    val dryRun: Boolean
) : Parcelable

@Parcelize
@Entity(tableName = "snapshots")
data class SnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: String,
    val wbtcCollateral: Double,
    val usdcDebt: Double,
    val ltv: Double,
    val wbtcPriceUsd: Double,
    val avgCostUsd: Double,
    val baseWbtc: Double,
    val healthFactor: Double
) : Parcelable
