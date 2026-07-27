package com.treasury.aaverebalancer.domain

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class LogEntry(
    val timestamp: String,
    val level: String,
    val message: String,
    val txHash: String? = null,
    val details: String? = null
) : Parcelable
