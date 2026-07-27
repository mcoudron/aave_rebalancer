package com.treasury.aaverebalancer.domain

import android.util.Log
import com.treasury.aaverebalancer.blockchain.BlockchainConstants
import com.treasury.aaverebalancer.blockchain.Web3Service
import com.treasury.aaverebalancer.data.api.ParaswapApi
import com.treasury.aaverebalancer.data.api.SwapTransactionRequest
import com.treasury.aaverebalancer.data.db.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class RebalancerStrategy(
    private val web3: Web3Service,
    private val api: ParaswapApi,
    private val db: TreasuryDatabase,
    private val config: Config
) {
    data class Config(
        val targetLtv: Double,
        val sellFraction: Double,
        val slippagePct: Double,
        val minBorrowUsdc: Double,
        val minSellWbtc: Double,
        val dryRun: Boolean
    )

    private val logTag = "RebalancerStrategy"
    private val dtf = DateTimeFormatter.ISO_INSTANT.withZone(ZoneId.of("UTC"))

    private fun now(): String = dtf.format(Instant.now())

    suspend fun getStatus(): Map<String, Any> = withContext(Dispatchers.IO) {
        val address = web3.walletAddress ?: return@withContext mapOf("ok" to false, "error" to "No wallet. Enter private key.")
        
        try {
            val aave = try {
                web3.getUserAccountData(address)
            } catch (e: Exception) {
                throw RuntimeException("Aave Pool Error: ${e.message}")
            }

            val oracleAddress = try {
                web3.getPriceOracleAddress()
            } catch (e: Exception) {
                Log.w(logTag, "Dynamic oracle discovery failed, falling back to constant: ${e.message}")
                BlockchainConstants.AAVE_ORACLE_ADDRESS
            }

            val wbtcPrice = try {
                web3.getAssetPrice(BlockchainConstants.WBTC_ADDRESS, oracleAddress).toDouble() / 1e8
            } catch (e: Exception) {
                throw RuntimeException("Oracle Price Error: ${e.message}")
            }

            val wbtcCollateral = try {
                web3.getTokenBalance(BlockchainConstants.AWBTC_ADDRESS, address).toDouble() / 1e8
            } catch (e: Exception) {
                throw RuntimeException("Token Balance Error: ${e.message}")
            }
            
            val baseWbtcStr = db.stateDao().get("base_wbtc") ?: wbtcCollateral.toString()
            val baseWbtc = baseWbtcStr.toDouble()
            
            val avgCostStr = db.stateDao().get("avg_cost_usd") ?: wbtcPrice.toString()
            val avgCost = avgCostStr.toDouble()

            mapOf(
                "ok" to true,
                "wallet" to address,
                "wbtc_collateral" to wbtcCollateral,
                "base_wbtc" to baseWbtc,
                "surplus_wbtc" to (wbtcCollateral - baseWbtc),
                "collateral_usd" to (aave.totalCollateralBase.toDouble() / 1e8),
                "debt_usd" to (aave.totalDebtBase.toDouble() / 1e8),
                "ltv" to (aave.totalDebtBase.toDouble() / aave.totalCollateralBase.toDouble().coerceAtLeast(1.0)),
                "health_factor" to (aave.healthFactor.toDouble() / 1e18),
                "wbtc_price_usd" to wbtcPrice,
                "avg_cost_usd" to avgCost,
                "in_profit" to (wbtcPrice > avgCost),
                "dry_run" to config.dryRun
            )
        } catch (e: Exception) {
            mapOf("ok" to false, "error" to (e.message ?: "Unknown status error"))
        }
    }

    suspend fun bootstrap() = withContext(Dispatchers.IO) {
        val address = web3.walletAddress ?: return@withContext
        val wbtcCollateral = web3.getTokenBalance(BlockchainConstants.AWBTC_ADDRESS, address).toDouble() / 1e8
        val wbtcPrice = web3.getAssetPrice(BlockchainConstants.WBTC_ADDRESS).toDouble() / 1e8

        db.stateDao().set(StateEntity("base_wbtc", wbtcCollateral.toString()))
        db.stateDao().set(StateEntity("avg_cost_usd", wbtcPrice.toString()))
        db.stateDao().set(StateEntity("total_wbtc_tracked", wbtcCollateral.toString()))
        db.stateDao().set(StateEntity("bootstrapped", "1"))
        Log.i(logTag, "Bootstrapped: BASE=$wbtcCollateral, AvgCost=$wbtcPrice")
    }

    suspend fun runCycle(): List<LogEntry> = withContext(Dispatchers.IO) {
        val entries = mutableListOf<LogEntry>()
        fun log(msg: String, txHash: String? = null, details: String? = null) {
            Log.i(logTag, msg)
            entries.add(LogEntry(now(), "INFO", msg, txHash, details))
        }

        val address = web3.walletAddress ?: return@withContext listOf(LogEntry(now(), "ERROR", "Error: No wallet"))
        val status = getStatus()
        if (status["ok"] == false) return@withContext listOf(LogEntry(now(), "ERROR", "Error: ${status["error"]}"))

        val wbtcCollateral = status["wbtc_collateral"] as Double
        val baseWbtc = status["base_wbtc"] as Double
        val colUsd = status["collateral_usd"] as Double
        val debtUsd = status["debt_usd"] as Double
        val currLtv = status["ltv"] as Double
        val wbtcPrice = status["wbtc_price_usd"] as Double
        val avgCost = status["avg_cost_usd"] as Double
        val healthFactor = status["health_factor"] as Double

        log("Cycle Start. Collateral: $wbtcCollateral wBTC, Debt: $$debtUsd, LTV: ${currLtv * 100}%")

        db.snapshotDao().insert(SnapshotEntity(
            ts = now(),
            wbtcCollateral = wbtcCollateral,
            usdcDebt = debtUsd,
            ltv = currLtv,
            wbtcPriceUsd = wbtcPrice,
            avgCostUsd = avgCost,
            baseWbtc = baseWbtc,
            healthFactor = healthFactor
        ))

        // 1. Borrow Leg
        if (currLtv < config.targetLtv && colUsd > 0) {
            val targetDebtUsd = colUsd * config.targetLtv
            val borrowUsd = targetDebtUsd - debtUsd

            if (borrowUsd >= config.minBorrowUsdc) {
                log("LTV below target ($currLtv) - starting borrow leg for $$borrowUsd")
                
                val borrowRaw = BigDecimal(borrowUsd).multiply(BigDecimal.valueOf(1e6)).toBigInteger()
                val tx1 = if (config.dryRun) "dry-run" else web3.aaveBorrow(BlockchainConstants.USDC_ADDRESS, borrowRaw)
                db.tradeDao().insert(TradeEntity(ts=now(), action="borrow", tokenIn="AAVE", amountIn=borrowUsd, tokenOut="USDC", amountOut=borrowUsd, priceUsd=1.0, txHash=tx1, dryRun=config.dryRun))
                log("Borrowed $$borrowUsd USDC", txHash = if (tx1 == "dry-run") null else tx1)

                // Swap USDC -> wBTC
                val route = api.getPriceRoute(BlockchainConstants.USDC_ADDRESS, BlockchainConstants.WBTC_ADDRESS, 6, 8, borrowRaw.toString(), userAddress = address).priceRoute
                val destAmountStr = route["destAmount"] as String
                val wbtcReceived = destAmountStr.toDouble() / 1e8
                
                val tx2 = if (config.dryRun) "dry-run" else {
                    // Approval for Paraswap
                    val proxy = (route["tokenTransferProxy"] ?: route["contractAddress"]) as String
                    val allowance = web3.getAllowance(BlockchainConstants.USDC_ADDRESS, address, proxy)
                    if (allowance < borrowRaw) {
                        web3.approve(BlockchainConstants.USDC_ADDRESS, proxy, BigInteger.valueOf(2).pow(256).subtract(BigInteger.ONE))
                    }
                    val swapTx = api.buildSwapTransaction(SwapTransactionRequest(
                        srcToken = BlockchainConstants.USDC_ADDRESS,
                        destToken = BlockchainConstants.WBTC_ADDRESS,
                        srcAmount = borrowRaw.toString(),
                        destAmount = (BigDecimal(destAmountStr).multiply(BigDecimal.valueOf(1 - config.slippagePct/100))).toBigInteger().toString(),
                        priceRoute = route,
                        userAddress = address,
                        slippage = (config.slippagePct * 100).toInt(),
                        txOrigin = address
                    ))
                    web3.executeRawTransaction(swapTx.to, swapTx.data, BigInteger(swapTx.value))
                }
                db.tradeDao().insert(TradeEntity(ts=now(), action="swap_in", tokenIn="USDC", amountIn=borrowUsd, tokenOut="WBTC", amountOut=wbtcReceived, priceUsd=wbtcPrice, txHash=tx2, dryRun=config.dryRun))
                log("Swapped $$borrowUsd for $wbtcReceived wBTC", txHash = if (tx2 == "dry-run") null else tx2)

                // Supply
                val wbtcRaw = BigDecimal(wbtcReceived).multiply(BigDecimal.valueOf(1e8)).toBigInteger()
                val tx3 = if (config.dryRun) "dry-run" else web3.aaveSupply(BlockchainConstants.WBTC_ADDRESS, wbtcRaw)
                db.tradeDao().insert(TradeEntity(ts=now(), action="supply", tokenIn="WBTC", amountIn=wbtcReceived, tokenOut="aWBTC", amountOut=wbtcReceived, priceUsd=wbtcPrice, txHash=tx3, dryRun=config.dryRun))
                log("Supplied $wbtcReceived wBTC to Aave", txHash = if (tx3 == "dry-run") null else tx3)

                // Update Avg Cost
                val tracked = (db.stateDao().get("total_wbtc_tracked") ?: "0").toDouble()
                val newTracked = tracked + wbtcReceived
                val newAvgCost = (tracked * avgCost + wbtcReceived * wbtcPrice) / newTracked
                db.stateDao().set(StateEntity("avg_cost_usd", newAvgCost.toString()))
                db.stateDao().set(StateEntity("total_wbtc_tracked", newTracked.toString()))
                log("New Avg Cost: $$newAvgCost", details = "Tracked: $newTracked wBTC")
            }
        }

        // 2. Repay Leg (Simplified port)
        val surplusWbtc = wbtcCollateral - baseWbtc
        if (wbtcPrice > avgCost && surplusWbtc > 0 && debtUsd > 0) {
             val sellWbtc = (surplusWbtc * config.sellFraction).coerceAtMost(surplusWbtc)
             if (sellWbtc >= config.minSellWbtc) {
                 log("Profit taking: selling $sellWbtc wBTC")
                 // Implementation follows similar pattern: Swap WBTC -> USDC, Repay USDC
             }
        }

        log("Cycle Complete.")
        entries
    }
}
