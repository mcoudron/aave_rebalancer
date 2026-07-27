package com.treasury.aaverebalancer.data.db

data class BackupData(
    val settings: Map<String, Any?>,
    val state: List<StateEntity>,
    val trades: List<TradeEntity>,
    val snapshots: List<SnapshotEntity>
)
