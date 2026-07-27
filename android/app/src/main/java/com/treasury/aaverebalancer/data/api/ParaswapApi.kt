package com.treasury.aaverebalancer.data.api

import com.google.gson.annotations.SerializedName
import retrofit2.http.*

data class PriceRouteResponse(
    @SerializedName("priceRoute") val priceRoute: Map<String, Any>
)

data class SwapTransactionRequest(
    val srcToken: String,
    val destToken: String,
    val srcAmount: String,
    val destAmount: String,
    val priceRoute: Map<String, Any>,
    val userAddress: String,
    val slippage: Int,
    val txOrigin: String
)

data class SwapTransactionResponse(
    val to: String,
    val data: String,
    val value: String,
    val gasPrice: String
)

interface ParaswapApi {
    @GET("prices")
    suspend fun getPriceRoute(
        @Query("srcToken") srcToken: String,
        @Query("destToken") destToken: String,
        @Query("srcDecimals") srcDecimals: Int,
        @Query("destDecimals") destDecimals: Int,
        @Query("amount") amount: String,
        @Query("side") side: String = "SELL",
        @Query("network") network: String = "137",
        @Query("userAddress") userAddress: String
    ): PriceRouteResponse

    @POST("transactions/137")
    suspend fun buildSwapTransaction(
        @Body request: SwapTransactionRequest
    ): SwapTransactionResponse
}
