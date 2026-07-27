package com.treasury.aaverebalancer.data.api

import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

object ParaswapClient {
    private const val BASE_URL = "https://apiv5.paraswap.io/"

    val instance: ParaswapApi by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ParaswapApi::class.java)
    }
}
